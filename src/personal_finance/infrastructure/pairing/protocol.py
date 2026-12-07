"""Версия приглашения, общая для Windows и Android."""

import re
from dataclasses import dataclass, field
from ipaddress import IPv4Address, IPv4Network

PRIVATE_NETWORKS = tuple(
    IPv4Network(value) for value in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")
)
INVITATION_PREFIX = "CROWN-LAN-2"
HELLO = b"CROWN-LAN\x02"
RECONNECT = b"CROWN-LAN\x03"
RECEIVE_BOOK = b"CROWN-LAN\x04"
SEND_BOOK = b"CROWN-LAN\x05"
SYNC_BOOK = b"CROWN-LAN\x07"
PREVIEW_BOOK = b"CROWN-LAN\x08"
VERIFY = b"V"
APPROVE = b"Y"
DECLINE = b"N"
CHALLENGE = b"P"
COMPLETE = b"D"
RECEIVED = b"A"
PROOF_CONTEXT = b"CROWN-LAN-DEVICE\x02"
_SECRET = re.compile(r"[0-9a-f]{64}")


def is_private_lan(address: str) -> bool:
    try:
        ip = IPv4Address(address)
    except ValueError:
        return False
    return any(ip in network for network in PRIVATE_NETWORKS)


@dataclass(frozen=True)
class Invitation:
    address: str
    port: int
    certificate_sha256: str
    ticket: bytes = field(repr=False)

    def __post_init__(self) -> None:
        if not is_private_lan(self.address):
            raise ValueError("Разрешён только частный IPv4-адрес локальной сети")
        if not 1024 <= self.port <= 65535:
            raise ValueError("Недопустимый порт")
        if _SECRET.fullmatch(self.certificate_sha256) is None or len(self.ticket) != 32:
            raise ValueError("Неверное приглашение")

    def qr_text(self) -> str:
        return ":".join(
            (
                INVITATION_PREFIX,
                self.address,
                str(self.port),
                self.certificate_sha256,
                self.ticket.hex(),
            )
        )
