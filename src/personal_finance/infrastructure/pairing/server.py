"""Одноразовый TLS-сеанс сопряжения, ограниченный временем показа QR."""

import hmac
import secrets
import socket
import ssl
import threading
import time
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from enum import Enum, auto
from pathlib import Path
from tempfile import TemporaryDirectory

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID

from personal_finance.infrastructure.pairing.protocol import (
    APPROVE,
    HELLO,
    RECEIVED,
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


def _server_context() -> tuple[ssl.SSLContext, str]:
    key = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Crown LAN")])
    now = datetime.now(UTC)
    cert = (
        x509.CertificateBuilder()
        .subject_name(name)
        .issuer_name(name)
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - timedelta(minutes=5))
        .not_valid_after(now + timedelta(minutes=10))
        .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
        .add_extension(x509.ExtendedKeyUsage([x509.oid.ExtendedKeyUsageOID.SERVER_AUTH]), False)
        .sign(key, hashes.SHA256())
    )
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    with TemporaryDirectory(prefix="crown-lan-") as directory:
        bundle = Path(directory) / "identity.pem"
        password = secrets.token_bytes(32)
        bundle.write_bytes(
            cert.public_bytes(serialization.Encoding.PEM)
            + key.private_bytes(
                serialization.Encoding.PEM,
                serialization.PrivateFormat.PKCS8,
                serialization.BestAvailableEncryption(password),
            )
        )
        context.load_cert_chain(bundle, password=password)
    return context, cert.fingerprint(hashes.SHA256()).hex()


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


class PairingServer:
    def __init__(self, address: str, *, lifetime: float = 120) -> None:
        if not is_private_lan(address) or not 0 < lifetime <= 120:
            raise ValueError("Недопустимый адрес или срок приглашения")
        self._context, pin = _server_context()
        self._listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        try:
            if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
                self._listener.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
            self._listener.bind((address, 0))
            self._listener.listen(2)
            self._listener.settimeout(0.25)
            port = self._listener.getsockname()[1]
            self.invitation = Invitation(address, port, pin, secrets.token_bytes(32))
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
                channel.settimeout(min(2.0, max(0.001, self._deadline - time.monotonic())))
                channel.sendall(APPROVE)
                acknowledgement = min(self._deadline, time.monotonic() + 2)
                if _read_exact(channel, 1, acknowledgement) != RECEIVED:
                    raise ConnectionError
                self._set_terminal(PairingPhase.CONNECTED)
                return True
        except OSError:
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
