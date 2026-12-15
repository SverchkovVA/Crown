import hashlib
import socket
import ssl
import sys
from collections.abc import Iterator
from contextlib import contextmanager
from pathlib import Path
from uuid import uuid4

import pytest
from cryptography.fernet import Fernet
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

from personal_finance.infrastructure.pairing import protocol, server, trusted_devices
from personal_finance.infrastructure.pairing.host_identity import HostIdentity
from personal_finance.infrastructure.pairing.protocol import (
    APPROVE,
    CHALLENGE,
    COMPLETE,
    HELLO,
    PROOF_CONTEXT,
    RECEIVED,
    RECONNECT,
    VERIFY,
)
from personal_finance.infrastructure.pairing.server import PairingPhase, PairingServer
from personal_finance.infrastructure.pairing.trusted_devices import TrustedDevices


class MemoryRegistry:
    def __init__(self) -> None:
        self.host = HostIdentity.create()
        self.peers: set[str] = set()

    def identity(self) -> HostIdentity:
        return self.host

    def list(self) -> tuple[str, ...]:
        return tuple(self.peers)

    def remember(self, peer: str) -> None:
        self.peers.add(peer)


@pytest.fixture
def registry() -> MemoryRegistry:
    return MemoryRegistry()


@pytest.fixture
def local_server(
    monkeypatch: pytest.MonkeyPatch, registry: MemoryRegistry
) -> Iterator[PairingServer]:
    # Подключение только внутри тестового процесса на loopback.
    monkeypatch.setattr(server, "is_private_lan", lambda addr: addr == "127.0.0.1")
    monkeypatch.setattr(protocol, "is_private_lan", lambda addr: addr == "127.0.0.1")
    pairing = PairingServer("127.0.0.1", registry, lifetime=5)
    try:
        yield pairing
    finally:
        pairing.close()
        pairing.wait(2)


@contextmanager
def _phone(pairing: PairingServer) -> Iterator[ssl.SSLSocket]:
    invitation = pairing.invitation
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    # Тестовый клиент проверяет сертификат ровно как Android: по SHA-256 из QR.
    context.check_hostname = False
    context.verify_mode = ssl.CERT_NONE
    with (
        socket.create_connection((invitation.address, invitation.port), timeout=2) as raw,
        context.wrap_socket(raw) as secure,
    ):
        cert = secure.getpeercert(binary_form=True)
        assert cert is not None
        assert hashlib.sha256(cert).hexdigest() == invitation.certificate_sha256
        yield secure


def _claim(pairing: PairingServer, phone: ssl.SSLSocket) -> str:
    phone.sendall(HELLO + pairing.invitation.ticket)
    with phone.makefile("rb") as stream:
        packet = stream.read(7)
    assert packet[:1] == VERIFY
    code = packet[1:].decode("ascii")
    assert len(code) == 6 and code.isdecimal()
    assert pairing.status().code == code
    return code


def _proof(phone: ssl.SSLSocket, key: ec.EllipticCurvePrivateKey, *, accepted: bool = True) -> str:
    with phone.makefile("rb") as stream:
        packet = stream.read(33)
    assert packet[:1] == CHALLENGE
    encoded = key.public_key().public_bytes(
        serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo
    )
    signature = key.sign(PROOF_CONTEXT + packet[1:], ec.ECDSA(hashes.SHA256()))
    phone.sendall(bytes((len(encoded), len(signature))) + encoded + signature)
    assert phone.recv(1) == (COMPLETE if accepted else b"")
    if accepted:
        phone.sendall(RECEIVED)
    return hashlib.sha256(encoded).hexdigest()


def test_private_addresses_and_versioned_qr(registry: MemoryRegistry) -> None:
    for address in ("127.0.0.1", "0.0.0.0", "8.8.8.8", "169.254.1.1", "172.32.0.1", "localhost"):
        assert not protocol.is_private_lan(address)
        with pytest.raises(ValueError):
            PairingServer(address, registry)
    invitation = protocol.Invitation("192.168.56.17", 51234, "01" * 32, bytes([0xAB]) * 32)
    assert invitation.qr_text() == f"CROWN-LAN-2:192.168.56.17:51234:{'01' * 32}:{'ab' * 32}"
    assert "ticket" not in repr(invitation)


def test_both_approvals_close_invitation(local_server: PairingServer) -> None:
    with _phone(local_server) as phone:
        _claim(local_server, phone)
        phone.sendall(APPROVE)
        phone.settimeout(0.15)
        with pytest.raises(TimeoutError):
            phone.recv(1)
        local_server.approve()
        phone.settimeout(2)
        _proof(phone, ec.generate_private_key(ec.SECP256R1()))
    local_server.wait(2)
    assert local_server.status().phase is PairingPhase.CONNECTED
    with pytest.raises(OSError), _phone(local_server):
        pytest.fail("Повтор использованного приглашения")


def test_unknown_ticket_is_rejected_without_using_invitation(local_server: PairingServer) -> None:
    with _phone(local_server) as phone:
        phone.sendall(HELLO + bytes(32))
        assert phone.recv(1) == b""
    assert local_server.status().phase is PairingPhase.WAITING
    with _phone(local_server) as phone:
        _claim(local_server, phone)
        local_server.approve()
        phone.settimeout(0.15)
        with pytest.raises(TimeoutError):
            phone.recv(1)
        phone.sendall(APPROVE)
        phone.settimeout(2)
        _proof(phone, ec.generate_private_key(ec.SECP256R1()))
    local_server.wait(2)
    assert local_server.status().phase is PairingPhase.CONNECTED


def test_closing_share_interrupts_claimed_phone(local_server: PairingServer) -> None:
    with _phone(local_server) as phone:
        _claim(local_server, phone)
        local_server.close()
        assert phone.recv(1) == b""
    local_server.wait(2)
    assert local_server.status().phase is PairingPhase.CANCELLED


def test_abandoned_claim_cannot_be_replaced(local_server: PairingServer) -> None:
    with _phone(local_server) as phone:
        _claim(local_server, phone)
    local_server.wait(2)
    assert local_server.status().phase is PairingPhase.INTERRUPTED


def test_only_selected_saved_key_can_reconnect(
    local_server: PairingServer, registry: MemoryRegistry
) -> None:
    key = ec.generate_private_key(ec.SECP256R1())
    with _phone(local_server) as phone:
        _claim(local_server, phone)
        local_server.approve()
        phone.sendall(APPROVE)
        selected = _proof(phone, key)
    local_server.wait(2)
    assert registry.list() == (selected,)
    connected = PairingServer("127.0.0.1", registry, known_peer=selected, lifetime=5)
    try:
        with _phone(connected) as phone:
            phone.sendall(RECONNECT)
            _proof(phone, ec.generate_private_key(ec.SECP256R1()), accepted=False)
        with _phone(connected) as phone:
            phone.sendall(RECONNECT)
            _proof(phone, key)
        connected.wait(2)
        assert connected.status().phase is PairingPhase.CONNECTED
    finally:
        connected.close()
    registry.peers.clear()
    with pytest.raises(ValueError):
        PairingServer("127.0.0.1", registry, known_peer=selected)


def test_book_grant_survives_reopen_and_stays_with_replica_and_peer(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    path = tmp_path / "devices.bin"
    registry = TrustedDevices(path)
    if sys.platform != "win32":
        # Вне Windows штатное хранилище обязано отказать до записи файла.
        with pytest.raises(OSError, match="профиль Windows"):
            registry.identity()
        assert not path.exists()

        # Подменяем только системную защиту на время этого теста.
        cipher = Fernet(Fernet.generate_key())

        def protect(data: bytes, *, decrypt: bool = False) -> bytes:
            return cipher.decrypt(data) if decrypt else cipher.encrypt(data)

        monkeypatch.setattr(trusted_devices, "protect_user_data", protect)

    original_identity = registry.identity().fingerprint
    phone, second = "a" * 64, "b" * 64
    replica, other_replica = str(uuid4()), str(uuid4())
    registry.remember(phone)
    registry.remember(second)
    registry.set_book_access(phone, replica, True)

    sealed = path.read_bytes()
    assert b"PRIVATE KEY" not in sealed and phone.encode() not in sealed
    reopened = TrustedDevices(path)
    assert reopened.identity().fingerprint == original_identity
    assert reopened.allows_book(phone, replica)
    assert not reopened.allows_book(phone, other_replica)
    assert not reopened.allows_book(second, replica)

    reopened.forget(phone)
    reopened.remember(phone)
    assert not reopened.allows_book(phone, replica)
    assert reopened.list() == (second, phone)


def test_idle_invitation_expires(monkeypatch: pytest.MonkeyPatch, registry: MemoryRegistry) -> None:
    monkeypatch.setattr(server, "is_private_lan", lambda _: True)
    monkeypatch.setattr(protocol, "is_private_lan", lambda _: True)
    pairing = PairingServer("127.0.0.1", registry, lifetime=0.1)
    try:
        pairing.wait(2)
        assert pairing.status().phase is PairingPhase.EXPIRED
        assert pairing.seconds_left() == 0
    finally:
        pairing.close()
