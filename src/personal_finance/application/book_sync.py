"""Приём версий в существующую Windows-реплику книги."""

from collections import Counter
from dataclasses import dataclass
from datetime import date
from hashlib import sha256

from sqlalchemy import Connection, text
from sqlalchemy.exc import IntegrityError

from personal_finance.application.book_restore import BookCopy, OperationRecord, read_book_copy
from personal_finance.application.book_transfer import shared_book_id
from personal_finance.application.vault import VaultSession
from personal_finance.domain.errors import ValidationError
from personal_finance.domain.ledger import Operation
from personal_finance.infrastructure.persistence.ledger_repository import revision_hash
from personal_finance.infrastructure.security.keys import canonical_json

_REASONS = {
    "conflict": "конфликты версий",
    "closed": "закрытые периоды",
    "dependency": "ожидание связанных версий",
    "validation": "ограничения журнала",
}


@dataclass(frozen=True, slots=True)
class SyncSummary:
    applied: int
    known: int
    pending: dict[str, int]

    def message(self) -> str:
        result = f"Принято версий: {self.applied}. Уже есть: {self.known}."
        if self.pending:
            reasons = ", ".join(f"{_REASONS[key]} · {count}" for key, count in self.pending.items())
            result += " Ожидают решения: " + reasons + "."
        return result


def _prepare_inbox(connection: Connection) -> None:
    connection.exec_driver_sql(
        """CREATE TABLE IF NOT EXISTS lan_sync_packets (
            digest TEXT PRIMARY KEY NOT NULL, payload BLOB NOT NULL
        ) STRICT"""
    )
    connection.exec_driver_sql(
        """CREATE TABLE IF NOT EXISTS lan_sync_pending (
            version TEXT PRIMARY KEY NOT NULL, entity TEXT NOT NULL, content_hash TEXT NOT NULL,
            packet TEXT NOT NULL REFERENCES lan_sync_packets(digest), reason TEXT NOT NULL
        ) STRICT"""
    )


def receive_versions(session: VaultSession, payload: bytes | bytearray) -> SyncSummary:
    copy = read_book_copy(payload)
    with session.mutex:
        session.ensure_open()
        if session.ledger is None:
            raise ValidationError("В открытой книге нет финансового журнала.")
        try:
            with session.engine.begin() as connection:
                if copy.origin != shared_book_id(connection, session.book_id):
                    raise ValidationError("На устройствах открыты разные книги.")
                _prepare_inbox(connection)
                return _apply(session, connection, copy, payload)
        except IntegrityError as exc:
            raise ValidationError("Связи записей пакета несовместимы с открытой книгой.") from exc


def _merge_catalog(session: VaultSession, connection: Connection, copy: BookCopy) -> None:
    for entry in copy.catalog:
        local = connection.execute(
            text("""SELECT e.kind, e.accepted_revision_id, r.content_hash, r.is_deleted
                FROM entities e JOIN entity_revisions r ON r.id=e.accepted_revision_id
                WHERE e.id=:id AND e.book_id=:book"""),
            {"id": entry.entity_id, "book": session.book_id},
        ).first()
        if local is None:
            session.add_copied_catalog_record(
                entry.kind, entry.fields, entry.entity_id, entry.revision_id, connection=connection
            )
            continue
        digest = sha256(canonical_json({"kind": entry.kind, "payload": entry.fields})).hexdigest()
        if tuple(local) != (entry.kind, entry.revision_id, digest, 0):
            raise ValidationError("Версии справочника в открытых копиях различаются.")


def _closed_months(connection: Connection, book: str) -> set[str]:
    has_periods = connection.exec_driver_sql(
        "SELECT 1 FROM sqlite_master WHERE type='table' AND name='period_revisions'"
    ).first()
    if has_periods is None:
        return set()
    return set(connection.execute(
        text("""SELECT p.month FROM entities e JOIN period_revisions p
            ON p.revision_id=e.accepted_revision_id
            WHERE e.book_id=:book AND e.kind='period' AND p.is_closed=1"""),
        {"book": book},
    ).scalars())


def _apply(
    session: VaultSession, connection: Connection, copy: BookCopy, payload: bytes | bytearray
) -> SyncSummary:
    _merge_catalog(session, connection, copy)
    versions = {
        row.id: (row.entity_id, row.content_hash)
        for row in connection.execute(
            text("""SELECT r.id,r.entity_id,r.content_hash FROM entity_revisions r
                JOIN entities e ON e.id=r.entity_id WHERE e.book_id=:book AND e.kind='operation'"""),
            {"book": session.book_id},
        )
    }
    heads = {
        row.id: (row.accepted_revision_id, date.fromisoformat(row.occurred_on))
        for row in connection.execute(
            text("""SELECT e.id,e.accepted_revision_id,p.occurred_on FROM entities e
                JOIN operation_revisions p ON p.revision_id=e.accepted_revision_id
                WHERE e.book_id=:book AND e.kind='operation'"""),
            {"book": session.book_id},
        )
    }
    previous_pending = {
        row.version: row.content_hash
        for row in connection.exec_driver_sql("SELECT version,content_hash FROM lan_sync_pending")
    }
    closed = _opened_months(connection, session.book_id)
    applied = known = 0
    waiting: list[tuple[str, str, str, str]] = []
    accepted: list[dict[str, str]] = []
    for record in copy.history:
        operation = record.operation
        identifier = operation.revision_id
        digest = revision_hash(operation.draft, operation.is_deleted, record.parent)
        old = versions.get(identifier)
        if previous_pending.get(identifier, digest) != digest or (
            old is not None and old != (operation.id, digest)
        ):
            raise ValidationError("Повторная версия содержит другие данные.")
        if old is not None:
            known += 1
            accepted.append({"version": identifier})
            continue
        reason = _blocked(record, heads.get(operation.id), versions, closed)
        if reason is None:
            try:
                with connection.begin_nested():
                    session.add_copied_operation(
                        connection, operation, record.parent, record.recorded_at, validate_state=True,
                    )
            except (ValidationError, IntegrityError):
                reason = "validation"
        if reason is None:
            versions[identifier] = (operation.id, digest)
            heads[operation.id] = (identifier, operation.draft.occurred_on)
            applied += 1
            accepted.append({"version": identifier})
        else:
            waiting.append((identifier, operation.id, digest, reason))
    if accepted:
        connection.execute(text("DELETE FROM lan_sync_pending WHERE version=:version"), accepted)
    if waiting:
        packet = sha256(payload).hexdigest()
        connection.execute(
            text("INSERT OR IGNORE INTO lan_sync_packets VALUES (:digest,:payload)"),
            {"digest": packet, "payload": bytes(payload)},
        )
        connection.execute(
            text("""INSERT INTO lan_sync_pending VALUES (:version,:entity,:digest,:packet,:reason)
                ON CONFLICT(version) DO UPDATE SET reason=excluded.reason"""),
            [
                {"version": version, "entity": entity, "digest": digest, "packet": packet, "reason": reason}
                for version, entity, digest, reason in waiting
            ],
        )
    connection.exec_driver_sql(
        """DELETE FROM lan_sync_packets WHERE NOT EXISTS (
            SELECT 1 FROM lan_sync_pending p WHERE p.packet=lan_sync_packets.digest
        )"""
    )
    totals = Counter(connection.exec_driver_sql("SELECT reason FROM lan_sync_pending").scalars())
    return SyncSummary(applied, known, dict(sorted(totals.items())))


def _blocked(
    record: OperationRecord,
    head: tuple[str, date] | None,
    known: dict[str, tuple[str, str]],
    closed: set[str],
) -> str | None:
    operation = record.operation
    if record.parent is not None and record.parent not in known:
        return "dependency"
    if (head[0] if head else None) != record.parent:
        return "conflict"
    purchase = operation.draft.refund_of_revision_id
    if purchase is not None and purchase not in known:
        return "dependency"
    dates = (operation.draft.occurred_on, head[1]) if head else (operation.draft.occurred_on,)
    if any(value.isoformat()[:7] in closed for value in dates):
        return "closed"
    return None


@dataclass(frozen=True, slots=True)
class PendingSyncReview:
    reason: str
    incoming: Operation
    local: Operation | None


def inspect_pending_versions(session: VaultSession) -> list[PendingSyncReview]:
    with session.mutex:
        session.ensure_open()
        with session.engine.connect() as connection:
            if not connection.exec_driver_sql(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='lan_sync_pending'"
            ).first():
                return []
            rows = connection.exec_driver_sql(
                "SELECT version,entity,reason,packet FROM lan_sync_pending ORDER BY packet,entity"
            ).all()
            by_packet: dict[str, dict[str, OperationRecord]] = {}
            local: dict[str, Operation | None] = {}
            pending = []
            for version, entity, reason, packet in rows:
                if packet not in by_packet:
                    blob = connection.execute(
                        text("SELECT payload FROM lan_sync_packets WHERE digest=:id"), {"id": packet}
                    ).scalar_one()
                    by_packet[packet] = {record.operation.revision_id: record for record in read_book_copy(blob).history}
                record = by_packet[packet][version]
                if entity not in local:
                    found = connection.execute(
                        text("SELECT 1 FROM entities WHERE id=:id AND book_id=:book AND kind='operation'"),
                        {"id": entity, "book": session.book_id},
                    ).first()
                    local[entity] = session.read_operation_history(connection, entity)[-1] if found else None
                pending.append(PendingSyncReview(_REASONS[reason], record.operation, local[entity]))
            return pending


def retry_pending_versions(session: VaultSession) -> SyncSummary:
    with session.mutex:
        session.ensure_open()
        with session.engine.connect() as connection:
            if not connection.exec_driver_sql(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='lan_sync_packets'"
            ).first():
                return SyncSummary(0, 0, {})
            packets = connection.exec_driver_sql("SELECT payload FROM lan_sync_packets ORDER BY rowid")
            payloads = [bytes(payload) for payload in packets.scalars()]
        applied = known = 0
        pending: dict[str, int] = {}
        for payload in payloads:
            result = receive_versions(session, payload)
            applied += result.applied
            known += result.known
            pending = result.pending
        return SyncSummary(applied, known, pending)
