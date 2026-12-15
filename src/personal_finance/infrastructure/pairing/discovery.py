"""Поиск адреса компьютера во время явно открытого приёма соединения."""

import socket
import threading
import time

from personal_finance.infrastructure.pairing.protocol import is_private_lan
from personal_finance.infrastructure.pairing.windows_addresses import pin_ipv4_interface

_GROUP = "239.255.46.25"
_PORT = 49626
_QUERY = b"CROWN-LAN-LOOKUP-1"
_COPY_QUERY = b"CROWN-LAN-OFFERS-1"
_REPLY = b"CROWN-LAN-FOUND-1"
_NONCE_SIZE = 16


class DiscoveryResponder:
    def __init__(
        self,
        address: str,
        port: int,
        certificate_sha256: str,
        *,
        offers_copy: bool = False,
        interface_index: int | None = None,
    ) -> None:
        self._queries = (_QUERY, _COPY_QUERY) if offers_copy else (_QUERY,)
        fingerprint = bytes.fromhex(certificate_sha256)
        if not is_private_lan(address) or not 1024 <= port <= 65535 or len(fingerprint) != 32:
            raise ValueError("Недопустимый адрес поиска Crown")
        self._identity = fingerprint + port.to_bytes(2, "big")
        self._receive = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self._reply = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            self._receive.bind(("", _PORT))
            membership = socket.inet_aton(_GROUP) + socket.inet_aton(address)
            self._receive.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, membership)
            self._receive.settimeout(0.25)
            if interface_index is not None:
                pin_ipv4_interface(self._reply, interface_index)
            self._reply.bind((address, 0))
            self._thread = threading.Thread(target=self._serve, name="crown-discovery", daemon=True)
            self._thread.start()
        except BaseException:
            self.close()
            raise

    def close(self) -> None:
        self._receive.close()
        self._reply.close()

    def _serve(self) -> None:
        size = len(_QUERY) + _NONCE_SIZE
        last_reply = 0.0
        while True:
            try:
                packet, target = self._receive.recvfrom(size + 1)
            except TimeoutError:
                continue
            except OSError:
                return
            now = time.monotonic()
            if (
                len(packet) != size
                or not packet.startswith(self._queries)
                or not is_private_lan(target[0])
                or now - last_reply < 0.1
            ):
                continue
            try:
                self._reply.sendto(_REPLY + packet[len(_QUERY) :] + self._identity, target)
            except OSError:
                return
            last_reply = now
