"""Короткие TLS-сеансы для сопряжения и проверки доверенного телефона."""

import hashlib
import hmac
import secrets
import socket
import ssl
import threading
import time
from dataclasses import dataclass
from enum import Enum, auto
from typing import Protocol

from cryptography.exceptions import InvalidSignature, UnsupportedAlgorithm
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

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
    Invitation,
    is_private_lan,
)


class PairingPhase(Enum):
    WAITING = auto()
    VERIFY = auto()
    CONNECTED = auto()
    EXPIRED = auto()
    CANCELLED = auto()
    INTERRUPTED = auto()


@dataclass(frozen=True)
class PairingStatus:
    phase: PairingPhase
    code: str | None = None
    local_approval: bool = False


class PeerRegistry(Protocol):
    def identity(self) -> HostIdentity: ...

    def list(self) -> tuple[str, ...]: ...

    def remember(self, peer: str) -> None: ...


def _read_exact(channel: ssl.SSLSocket, length: int, deadline: float) -> bytes:
    data = bytearray()
    while len(data) < length:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise TimeoutError
        channel.settimeout(remaining)
        chunk = channel.recv(length - len(data))
        if not chunk:
            raise ConnectionError
        data.extend(chunk)
    return bytes(data)


def _read_proof(channel: ssl.SSLSocket, deadline: float, challenge: bytes) -> str:
    lengths = _read_exact(channel, 2, deadline)
    key_size, signature_size = lengths
    if not 1 <= key_size <= 160 or not 8 <= signature_size <= 80:
        raise ValueError("Недопустимый размер подтверждения устройства")
    encoded = _read_exact(channel, key_size, deadline)
    signature = _read_exact(channel, signature_size, deadline)
    public = serialization.load_der_public_key(encoded)
    if not isinstance(public, ec.EllipticCurvePublicKey) or not isinstance(
        public.curve, ec.SECP256R1
    ):
        raise ValueError("Недопустимый ключ телефона")
    canonical = public.public_bytes(
        serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo
    )
    if canonical != encoded:
        raise ValueError("Неканонический ключ телефона")
    public.verify(signature, PROOF_CONTEXT + challenge, ec.ECDSA(hashes.SHA256()))
    return hashlib.sha256(canonical).hexdigest()


class PairingServer:
    def __init__(
        self,
        address: str,
        registry: PeerRegistry,
        *,
        port: int = 0,
        lifetime: float = 120,
        known_peer: str | None = None,
    ) -> None:
        if not is_private_lan(address) or not 0 < lifetime <= 120:
            raise ValueError("Недопустимый адрес или срок приглашения")
        if known_peer is not None and known_peer not in registry.list():
            raise ValueError("Телефон больше не сохранён")
        identity = registry.identity()
        self._context = identity.server_context()
        self._registry = registry
        self.known_peer = known_peer
        self._listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        try:
            if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
                self._listener.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
            self._listener.bind((address, port))
            self._listener.listen(2)
            self._listener.settimeout(0.25)
            port = self._listener.getsockname()[1]
            self.invitation = Invitation(
                address, port, identity.fingerprint, secrets.token_bytes(32)
            )
        except BaseException:
            self._listener.close()
            raise
        self._deadline = time.monotonic() + lifetime
        self._lock = threading.Lock()
        self._approved = threading.Event()
        self._active: socket.socket | None = None
        self._status = PairingStatus(PairingPhase.WAITING)
        self._thread = threading.Thread(target=self._serve, name="crown-pairing", daemon=True)
        try:
            self._thread.start()
        except BaseException:
            self._listener.close()
            raise

    def seconds_left(self) -> int:
        return max(0, int(self._deadline - time.monotonic() + 0.999))

    def status(self) -> PairingStatus:
        with self._lock:
            return self._status

    def approve(self) -> None:
        with self._lock:
            if self._status.phase is PairingPhase.VERIFY and self.seconds_left():
                self._status = PairingStatus(PairingPhase.VERIFY, self._status.code, True)
                self._approved.set()

    def close(self) -> None:
        with self._lock:
            if self._status.phase in (PairingPhase.WAITING, PairingPhase.VERIFY):
                self._status = PairingStatus(PairingPhase.CANCELLED)
            self._approved.set()
            current = self._active
        self._listener.close()
        if current is not None:
            try:
                current.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            finally:
                current.close()

    def wait(self, timeout: float) -> None:
        self._thread.join(timeout)

    def _set_terminal(self, phase: PairingPhase) -> None:
        with self._lock:
            if self._status.phase in (PairingPhase.WAITING, PairingPhase.VERIFY):
                self._status = PairingStatus(phase)

    def _serve(self) -> None:
        try:
            while time.monotonic() < self._deadline:
                try:
                    raw, peer = self._listener.accept()
                except TimeoutError:
                    continue
                with raw:
                    if is_private_lan(peer[0]) and self._try_peer(raw):
                        return
            self._set_terminal(PairingPhase.EXPIRED)
        except OSError:
            self._set_terminal(PairingPhase.INTERRUPTED)
        finally:
            self._listener.close()

    def _try_peer(self, raw: socket.socket) -> bool:
        deadline = min(self._deadline, time.monotonic() + 4)
        claimed = False
        try:
            with self._lock:
                if self._status.phase is not PairingPhase.WAITING:
                    return True
                channel = self._context.wrap_socket(
                    raw, server_side=True, do_handshake_on_connect=False
                )
                self._active = channel
            with channel:
                channel.settimeout(max(0.001, deadline - time.monotonic()))
                channel.do_handshake()
                if self.known_peer is not None:
                    if _read_exact(channel, len(RECONNECT), deadline) != RECONNECT:
                        return False
                    return self._finish_peer(channel, deadline)
                expected = HELLO + self.invitation.ticket
                if not hmac.compare_digest(_read_exact(channel, len(expected), deadline), expected):
                    return False
                code = f"{secrets.randbelow(1_000_000):06}"
                with self._lock:
                    if self._status.phase is not PairingPhase.WAITING:
                        return True
                    claimed = True
                    self._status = PairingStatus(PairingPhase.VERIFY, code)
                channel.sendall(VERIFY + code.encode("ascii"))
                if _read_exact(channel, 1, self._deadline) != APPROVE:
                    raise ConnectionError
                self._approved.wait(max(0.0, self._deadline - time.monotonic()))
                with self._lock:
                    if self._status.phase is not PairingPhase.VERIFY:
                        return True
                    if not self._status.local_approval or time.monotonic() >= self._deadline:
                        raise TimeoutError
                proof_deadline = min(self._deadline, time.monotonic() + 6)
                return self._finish_peer(channel, proof_deadline)
        except (OSError, ValueError, InvalidSignature, UnsupportedAlgorithm):
            if claimed:
                phase = (
                    PairingPhase.EXPIRED
                    if time.monotonic() >= self._deadline
                    else PairingPhase.INTERRUPTED
                )
                self._set_terminal(phase)
            return claimed
        finally:
            with self._lock:
                self._active = None

    def _finish_peer(self, channel: ssl.SSLSocket, deadline: float) -> bool:
        challenge = secrets.token_bytes(32)
        channel.settimeout(max(0.001, deadline - time.monotonic()))
        channel.sendall(CHALLENGE + challenge)
        fingerprint = _read_proof(channel, deadline, challenge)
        with self._lock:
            if time.monotonic() >= deadline:
                raise TimeoutError
            if self.known_peer is None:
                if self._status.phase is not PairingPhase.VERIFY:
                    return True
                self._registry.remember(fingerprint)
            elif (
                fingerprint != self.known_peer
                or self._status.phase is not PairingPhase.WAITING
                or fingerprint not in self._registry.list()
            ):
                return False
        channel.sendall(COMPLETE)
        if _read_exact(channel, 1, deadline) != RECEIVED:
            raise ConnectionError
        self._set_terminal(PairingPhase.CONNECTED)
        return True
