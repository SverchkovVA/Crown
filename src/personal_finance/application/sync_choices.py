"""Пакет решений поверх снимка синхронизации, с ограничением общего размера."""

from dataclasses import dataclass
from struct import pack
from uuid import UUID

from sqlalchemy import Connection

from personal_finance.domain.errors import ValidationError

CHOICE_MAGIC = b"CROWN-LAN-CHOICE\x01"
MAX_PACKET_BYTES = 8 * 1024 * 1024


@dataclass(frozen=True, slots=True)
class SyncChoice:
    revision: str
    entity: str
    first: str
    second: str

    @property
    def parents(self) -> tuple[str, str]:
        return self.first, self.second


def decode_choices(data: bytes | bytearray) -> tuple[bytes | bytearray, dict[str, SyncChoice]]:
    if len(data) > MAX_PACKET_BYTES:
        raise ValidationError("Пакет синхронизации превышает допустимый размер.")
    if not data.startswith(CHOICE_MAGIC):
        return data, {}
    offset = len(CHOICE_MAGIC)
    end = offset + 4
    count = int.from_bytes(data[offset:end], "big")
    if not 1 <= count <= 100_000 or end + count * 64 >= len(data):
        raise ValidationError("Некорректный список решений синхронизации.")
    decisions: dict[str, SyncChoice] = {}
    view = memoryview(data)
    for offset in range(end, end + count * 64, 64):
        ids = tuple(
            UUID(bytes=bytes(view[pos : pos + 16])) for pos in range(offset, offset + 64, 16)
        )
        revision, entity, first, second = map(str, ids)
        if (
            any(not identifier.int for identifier in ids)
            or first >= second
            or revision in (first, second)
            or revision in decisions
        ):
            raise ValidationError("В пакете найдено некорректное решение конфликта.")
        decisions[revision] = SyncChoice(revision, entity, first, second)
    return data[end + count * 64 :], decisions


def encode_choices(data: bytearray, decisions: dict[str, SyncChoice]) -> bytearray:
    if not decisions:
        return data
    if len(data) + len(CHOICE_MAGIC) + 4 + len(decisions) * 64 > MAX_PACKET_BYTES:
        raise ValidationError("Пакет синхронизации превышает допустимый размер.")
    result = bytearray(CHOICE_MAGIC)
    result.extend(pack(">I", len(decisions)))
    for choice in decisions.values():
        for identifier in (choice.revision, choice.entity, choice.first, choice.second):
            result.extend(UUID(identifier).bytes)
    result.extend(data)
    return result


def read_choices(connection: Connection) -> dict[str, SyncChoice]:
    if not connection.exec_driver_sql(
        "SELECT 1 FROM sqlite_master WHERE type='table' AND name='lan_sync_choices'"
    ).first():
        return {}
    return {
        row.revision: SyncChoice(row.revision, row.entity, row.first_parent, row.second_parent)
        for row in connection.exec_driver_sql(
            "SELECT revision,entity,first_parent,second_parent FROM lan_sync_choices"
        )
    }


def save_choice(connection: Connection, value: SyncChoice) -> None:
    connection.exec_driver_sql(
        """CREATE TABLE IF NOT EXISTS lan_sync_choices (
            revision TEXT PRIMARY KEY NOT NULL, entity TEXT NOT NULL,
            first_parent TEXT NOT NULL, second_parent TEXT NOT NULL
        ) STRICT"""
    )
    connection.exec_driver_sql(
        "INSERT INTO lan_sync_choices VALUES (?,?,?,?)",
        (value.revision, value.entity, value.first, value.second),
    )
