"""Короткие TLS-сеансы для сопряжения и проверки доверенного телефона."""

import hashlib
import hmac
import secrets
import socket
import ssl
import threading
import time
from collections.abc import Callable
from dataclasses import dataclass
from enum import Enum, auto
from struct import pack, unpack
from typing import Protocol

from cryptography.exceptions import InvalidSignature, UnsupportedAlgorithm
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

from personal_finance.domain.errors import FinanceError
from personal_finance.infrastructure.pairing.host_identity import HostIdentity
from personal_finance.infrastructure.pairing.protocol import (
    APPROVE,
    CHALLENGE,
    COMPLETE,
    DECLINE,
    HELLO,
    PREVIEW_BOOK,
    PROOF_CONTEXT,
    RECEIVE_BOOK,
    RECEIVED,
    RECONNECT,
    SEND_BOOK,
    SYNC_BOOK,
    VERIFY,
    Invitation,
    is_private_lan,
)
from personal_finance.infrastructure.pairing.windows_addresses import pin_ipv4_interface


class PairingPhase(Enum):
    WAITING = auto()
    VERIFY = auto()
    INCOMING = auto()
    CONNECTED = auto()
    COPYING = auto()
    EXPIRED = auto()
    CANCELLED = auto()
    INTERRUPTED = auto()


@dataclass(frozen=True)
class PairingStatus:
    phase: PairingPhase
    code: str | None = None
    local_approval: bool = False
    title: str | None = None
    message: str | None = None


@dataclass(frozen=True)
class BookOffer:
    title: str
    payload: bytearray
    allowed: Callable[[], bool]

    def clear(self) -> None:
        self.payload[:] = bytes(len(self.payload))


@dataclass(frozen=True)
class BookExchange:
    family: bytes
    payload: bytearray
    allowed: Callable[[], bool]
    merge: Callable[[bytearray], str]

    def clear(self) -> None:
        self.payload[:] = bytes(len(self.payload))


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
        interface_index: int | None = None,
        known_peer: str | None = None,
        book: BookOffer | None = None,
        receive_book: Callable[[str, bytearray], None] | None = None,
        exchange: BookExchange | None = None,
    ) -> None:
        if not is_private_lan(address) or not 0 < lifetime <= 120:
            raise ValueError("Недопустимый адрес или срок приглашения")
        if known_peer is not None and known_peer not in registry.list():
            raise ValueError("Телефон больше не сохранён")
        if book is not None and (known_peer is None or not book.allowed()):
            raise ValueError("Для этой книги нет разрешения телефона")
        if receive_book is not None and (known_peer is None or book is not None):
            raise ValueError("Для приёма книги выберите один доверенный телефон")
        if exchange is not None and (
            known_peer is None
            or book is not None
            or receive_book is not None
            or len(exchange.family) != 16
            or not exchange.allowed()
        ):
            raise ValueError("Для обмена требуется разрешение выбранного телефона")
        identity = registry.identity()
        self._context = identity.server_context()
        self._registry = registry
        self.known_peer = known_peer
        self.book = book
        self._interface_index = interface_index
        self.receive_book = receive_book
        self.exchange = exchange
        self._listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        try:
            if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
                self._listener.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
            if interface_index is not None:
                pin_ipv4_interface(self._listener, interface_index)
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
            elif self._status.phase is PairingPhase.INCOMING and self.seconds_left():
                self._status = PairingStatus(
                    PairingPhase.INCOMING, local_approval=True, title=self._status.title
                )
                self._approved.set()

    def close(self) -> None:
        with self._lock:
            if self._status.phase in (
                PairingPhase.WAITING,
                PairingPhase.VERIFY,
                PairingPhase.INCOMING,
                PairingPhase.COPYING,
            ):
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

    def _set_terminal(self, phase: PairingPhase, message: str | None = None) -> None:
        with self._lock:
            if self._status.phase in (
                PairingPhase.WAITING,
                PairingPhase.VERIFY,
                PairingPhase.INCOMING,
                PairingPhase.COPYING,
            ):
                self._status = PairingStatus(phase, message=message)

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
            if self.book is not None:
                self.book.clear()
            if self.exchange is not None:
                self.exchange.clear()

    def _try_peer(self, raw: socket.socket) -> bool:
        deadline = min(self._deadline, time.monotonic() + 4)
        claimed = False
        try:
            with self._lock:
                if self._status.phase is not PairingPhase.WAITING:
                    return True
                if self._interface_index is not None:
                    pin_ipv4_interface(raw, self._interface_index)
                channel = self._context.wrap_socket(
                    raw, server_side=True, do_handshake_on_connect=False
                )
                self._active = channel
            with channel:
                channel.settimeout(max(0.001, deadline - time.monotonic()))
                channel.do_handshake()
                if self.known_peer is not None:
                    mode = RECONNECT
                    if self.book is not None:
                        mode = RECEIVE_BOOK
                    elif self.receive_book is not None:
                        mode = SEND_BOOK
                    elif self.exchange is not None:
                        mode = SYNC_BOOK
                    request = _read_exact(channel, len(mode), deadline)
                    preview = request == PREVIEW_BOOK and mode == RECEIVE_BOOK
                    if request != mode and not preview:
                        return False
                    return self._finish_peer(channel, deadline, preview=preview)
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

    def _finish_peer(
        self, channel: ssl.SSLSocket, deadline: float, *, preview: bool = False
    ) -> bool:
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
        if preview:
            if self.book is not None and self.book.allowed():
                channel.sendall(COMPLETE)
            return False
        if self.exchange is not None:
            return self._sync_book(channel, self.exchange)
        if self.book is not None:
            return self._send_book(channel, self.book)
        if self.receive_book is not None:
            return self._receive_book(channel, self.receive_book)
        channel.sendall(COMPLETE)
        if _read_exact(channel, 1, deadline) != RECEIVED:
            raise ConnectionError
        self._set_terminal(PairingPhase.CONNECTED)
        return True

    def _send_book(self, channel: ssl.SSLSocket, book: BookOffer) -> bool:
        try:
            if not book.allowed():
                raise ConnectionError
            title = book.title.encode("utf-8")
            if not 1 <= len(title) <= 400 or not 1 <= len(book.payload) <= 8 * 1024 * 1024:
                raise ValueError("Недопустимый размер книги")
            channel.sendall(COMPLETE + pack(">H", len(title)) + title)
            response = _read_exact(channel, 1, self._deadline)
            if response == DECLINE:
                self._set_terminal(PairingPhase.CANCELLED, "На телефоне отклонили копию.")
                return True
            if response != APPROVE:
                raise ConnectionError
            with self._lock:
                if self._status.phase is not PairingPhase.WAITING or not book.allowed():
                    raise ConnectionError
                self._status = PairingStatus(PairingPhase.COPYING)
            self._send_payload(channel, book.payload)
            if _read_exact(channel, 1, self._deadline) != RECEIVED:
                raise ConnectionError
            self._set_terminal(PairingPhase.CONNECTED)
        except (OSError, ValueError):
            self._set_terminal(PairingPhase.INTERRUPTED)
        return True

    def _send_payload(self, channel: ssl.SSLSocket, payload: bytearray) -> None:
        if not 1 <= len(payload) <= 8 * 1024 * 1024:
            raise ValueError("Недопустимый размер книги")
        remaining = self._deadline - time.monotonic()
        if remaining <= 0:
            raise TimeoutError
        channel.settimeout(remaining)
        channel.sendall(pack(">I", len(payload)))
        channel.sendall(payload)

    def _read_payload(self, channel: ssl.SSLSocket) -> bytearray:
        (size,) = unpack(">I", _read_exact(channel, 4, self._deadline))
        if not 1 <= size <= 8 * 1024 * 1024:
            raise ValueError("Недопустимый размер книги")
        payload = bytearray(size)
        try:
            view = memoryview(payload)
            offset = 0
            while offset < size:
                remaining = self._deadline - time.monotonic()
                if remaining <= 0:
                    raise TimeoutError
                channel.settimeout(remaining)
                received = channel.recv_into(view[offset:])
                if not received:
                    raise ConnectionError
                offset += received
            return payload
        except BaseException:
            payload[:] = bytes(size)
            raise

    def _sync_book(self, channel: ssl.SSLSocket, exchange: BookExchange) -> bool:
        try:
            if not exchange.allowed():
                raise ConnectionError
            channel.sendall(COMPLETE + exchange.family)
            response = _read_exact(channel, 1, self._deadline)
            if response != APPROVE:
                raise ValueError("На устройствах открыты разные книги или доступ отозван.")
            with self._lock:
                if self._status.phase is not PairingPhase.WAITING or not exchange.allowed():
                    raise ConnectionError
                self._status = PairingStatus(PairingPhase.COPYING)
            self._send_payload(channel, exchange.payload)
            if _read_exact(channel, 1, self._deadline) != RECEIVED:
                raise ConnectionError
            payload = self._read_payload(channel)
            try:
                if not exchange.allowed():
                    raise ConnectionError
                message = exchange.merge(payload)
            finally:
                payload[:] = bytes(len(payload))
            self._acknowledge(
                channel,
                "Компьютер обработал версии, но не смог отправить подтверждение. Повторите обмен.",
                message,
            )
        except FinanceError as error:
            self._set_terminal(PairingPhase.INTERRUPTED, str(error))
        except (OSError, ValueError):
            self._set_terminal(
                PairingPhase.INTERRUPTED,
                "Обмен не подтверждён обеими сторонами. Сверьте открытые копии и повторите обмен.",
            )
        return True

    def _acknowledge(
        self, channel: ssl.SSLSocket, failure: str, message: str | None = None
    ) -> None:
        # После публикации итога окно может закрыть сокет.
        try:
            channel.sendall(RECEIVED)
        except OSError:
            self._set_terminal(PairingPhase.INTERRUPTED, failure)
        else:
            self._set_terminal(PairingPhase.CONNECTED, message)

    def _receive_book(self, channel: ssl.SSLSocket, save: Callable[[str, bytearray], None]) -> bool:
        try:
            channel.sendall(COMPLETE)
            (size,) = unpack(">H", _read_exact(channel, 2, self._deadline))
            if not 1 <= size <= 400:
                raise ValueError
            title = _read_exact(channel, size, self._deadline).decode("utf-8", errors="strict")
            if not title.strip() or len(title) > 100 or any(ord(char) < 32 for char in title):
                raise ValueError
            with self._lock:
                if self._status.phase is not PairingPhase.WAITING:
                    return True
                self._status = PairingStatus(PairingPhase.INCOMING, title=title)
            self._approved.wait(max(0.0, self._deadline - time.monotonic()))
            with self._lock:
                if self._status.phase is not PairingPhase.INCOMING:
                    return True
                if not self._status.local_approval or self.seconds_left() == 0:
                    raise TimeoutError
                self._status = PairingStatus(PairingPhase.COPYING)
            channel.sendall(APPROVE)
            payload = self._read_payload(channel)
            try:
                save(title, payload)
            finally:
                payload[:] = bytes(len(payload))
            self._acknowledge(
                channel,
                "Книга сохранена на компьютере. Подтверждение не удалось отправить.",
            )
        except FinanceError as error:
            self._set_terminal(PairingPhase.INTERRUPTED, str(error))
        except (OSError, ValueError):
            self._set_terminal(PairingPhase.INTERRUPTED)
        return True
