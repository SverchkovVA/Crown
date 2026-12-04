import hashlib
import socket
import ssl
from collections.abc import Iterator
from contextlib import contextmanager

import pytest

from personal_finance.infrastructure.pairing import protocol, server
from personal_finance.infrastructure.pairing.protocol import APPROVE, HELLO, RECEIVED, VERIFY
from personal_finance.infrastructure.pairing.server import PairingPhase, PairingServer


@pytest.fixture
def local_server(monkeypatch: pytest.MonkeyPatch) -> Iterator[PairingServer]:
    # Подключение только внутри тестового процесса на loopback.
    monkeypatch.setattr(server, "is_private_lan", lambda addr: addr == "127.0.0.1")
    monkeypatch.setattr(protocol, "is_private_lan", lambda addr: addr == "127.0.0.1")
    pairing = PairingServer("127.0.0.1", lifetime=5)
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


def test_private_addresses_and_versioned_qr() -> None:
    for address in ("127.0.0.1", "0.0.0.0", "8.8.8.8", "169.254.1.1", "172.32.0.1", "localhost"):
        assert not protocol.is_private_lan(address)
        with pytest.raises(ValueError):
            PairingServer(address)
    invitation = protocol.Invitation("192.168.56.17", 51234, "01" * 32, bytes([0xAB]) * 32)
    assert invitation.qr_text() == f"CROWN-LAN-1:192.168.56.17:51234:{'01' * 32}:{'ab' * 32}"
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
        assert phone.recv(1) == APPROVE
        phone.sendall(RECEIVED)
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
        assert phone.recv(1) == APPROVE
        phone.sendall(RECEIVED)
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


def test_idle_invitation_expires(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(server, "is_private_lan", lambda _: True)
    monkeypatch.setattr(protocol, "is_private_lan", lambda _: True)
    pairing = PairingServer("127.0.0.1", lifetime=0.1)
    try:
        pairing.wait(2)
        assert pairing.status().phase is PairingPhase.EXPIRED
        assert pairing.seconds_left() == 0
    finally:
        pairing.close()
