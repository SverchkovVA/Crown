"""Приём версий в существующую Windows-реплику книги."""

from collections import Counter
from dataclasses import dataclass, replace
from datetime import date
from hashlib import sha256
from uuid import uuid4

from sqlalchemy import Connection, text
from sqlalchemy.exc import IntegrityError

from personal_finance.application.book_restore import BookCopy, OperationRecord, read_book_copy
from personal_finance.application.book_transfer import shared_book_id
from personal_finance.application.catalog import utc_now
from personal_finance.application.sync_choices import (
    SyncChoice,
    decode_choices,
    read_choices,
    save_choice,
)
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
    "resolved": "сохранённая версия решённого конфликта",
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


def read_sync_packet(payload: bytes | bytearray) -> tuple[BookCopy, dict[str, SyncChoice]]:
    plain, choices = decode_choices(payload)
    try:
        copy = read_book_copy(plain, choices)
        if choices.keys() - {record.operation.revision_id for record in copy.history}:
            raise ValidationError("В пакете не хватает версии для решения конфликта.")
        return copy, choices
    finally:
        if isinstance(plain, bytearray) and plain is not payload:
            plain[:] = bytes(len(plain))


def receive_versions(session: VaultSession, payload: bytes | bytearray) -> SyncSummary:
    copy, incoming_choices = read_sync_packet(payload)
    with session.mutex:
        session.ensure_open()
        if session.ledger is None:
            raise ValidationError("В открытой книге нет финансового журнала.")
        try:
            with session.engine.begin() as connection:
                if copy.origin != shared_book_id(connection, session.book_id):
                    raise ValidationError("На устройствах открыты разные книги.")
                _prepare_inbox(connection)
                return _apply(session, connection, copy, payload, incoming_choices)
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
    return set(
        connection.execute(
            text("""SELECT p.month FROM entities e JOIN period_revisions p
            ON p.revision_id=e.accepted_revision_id
            WHERE e.book_id=:book AND e.kind='period' AND p.is_closed=1"""),
            {"book": book},
        ).scalars()
    )


def _apply(
    session: VaultSession,
    connection: Connection,
    copy: BookCopy,
    payload: bytes | bytearray,
    choices: dict[str, SyncChoice],
) -> SyncSummary:
    _merge_catalog(session, connection, copy)
    versions = {
        row.id: (row.entity_id, row.content_hash, row.parent_id)
        for row in connection.execute(
            text("""SELECT r.id,r.entity_id,r.content_hash,p.parent_id FROM entity_revisions r
                JOIN entities e ON e.id=r.entity_id
                LEFT JOIN revision_parents p ON p.revision_id=r.id
                WHERE e.book_id=:book AND e.kind='operation'"""),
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
        row.version: (row.content_hash, row.reason)
        for row in connection.exec_driver_sql(
            "SELECT version,content_hash,reason FROM lan_sync_pending"
        )
    }
    local_choices = read_choices(connection)
    records = {record.operation.revision_id: record for record in copy.history}
    closed = _closed_months(connection, session.book_id)
    applied = known = 0
    waiting: dict[str, dict[str, str]] = {}
    accepted: list[dict[str, str]] = []
    for record in copy.history:
        operation = record.operation
        identifier = operation.revision_id
        choice = choices.get(identifier)
        digest = _receipt_hash(record, choice)
        old = versions.get(identifier)
        prior = previous_pending.get(identifier)
        if (prior is not None and prior[0] != digest) or (
            old is not None
            and (
                old[0] != operation.id
                or choice != local_choices.get(identifier)
                or old[1]
                != revision_hash(
                    operation.draft, operation.is_deleted, old[2] if choice else record.parent
                )
            )
        ):
            raise ValidationError("Повторная версия содержит другие данные.")
        if old is not None:
            known += 1
            accepted.append({"version": identifier})
            if choice is not None:
                _archive_before(record.parent, records, waiting, versions)
            continue
        if prior is not None and prior[1] == "resolved":
            known += 1
            continue
        head = heads.get(operation.id)
        adapted = record
        if choice is not None and head is not None and head[0] in choice.parents:
            adapted = replace(record, parent=head[0])
        reason = _blocked(adapted, head, versions, closed)
        if (
            reason == "dependency"
            and head is not None
            and (
                choice is not None
                or previous_pending.get(record.parent or "", ("", ""))[1] == "resolved"
            )
        ):
            reason = "conflict"
        if (
            reason is None
            and choice is not None
            and record.parent is not None
            and records[record.parent].operation.draft.occurred_on.isoformat()[:7] in closed
        ):
            reason = "closed"
        if reason is None:
            try:
                with connection.begin_nested():
                    session.add_copied_operation(
                        connection,
                        operation,
                        adapted.parent,
                        record.recorded_at,
                        validate_state=True,
                        resolving=choice is not None,
                    )
                    if choice is not None:
                        save_choice(connection, choice)
            except (ValidationError, IntegrityError):
                reason = "validation"
        if reason is None:
            versions[identifier] = (
                operation.id,
                revision_hash(operation.draft, operation.is_deleted, adapted.parent),
                adapted.parent,
            )
            heads[operation.id] = (identifier, operation.draft.occurred_on)
            applied += 1
            accepted.append({"version": identifier})
            if choice is not None:
                _archive_before(record.parent, records, waiting, versions)
        else:
            waiting[identifier] = {
                "version": identifier,
                "entity": operation.id,
                "digest": digest,
                "reason": reason,
            }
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
            [{**row, "packet": packet} for row in waiting.values()],
        )
    connection.exec_driver_sql(
        """DELETE FROM lan_sync_packets WHERE NOT EXISTS (
            SELECT 1 FROM lan_sync_pending p WHERE p.packet=lan_sync_packets.digest
        )"""
    )
    totals: Counter[str] = Counter(
        connection.exec_driver_sql(
            "SELECT reason FROM lan_sync_pending WHERE reason<>'resolved'"
        ).scalars()
    )
    return SyncSummary(applied, known, dict(sorted(totals.items())))


def _receipt_hash(record: OperationRecord, choice: SyncChoice | None) -> str:
    operation = record.operation
    if choice is None:
        return revision_hash(operation.draft, operation.is_deleted, record.parent)
    digest = revision_hash(operation.draft, operation.is_deleted, choice.first)
    return sha256(canonical_json({"digest": digest, "parents": choice.parents})).hexdigest()


def _archive_before(
    parent: str | None,
    records: dict[str, OperationRecord],
    waiting: dict[str, dict[str, str]],
    versions: dict[str, tuple[str, str, str | None]],
) -> None:
    while parent is not None and parent not in versions:
        if parent in waiting:
            waiting[parent]["reason"] = "resolved"
        parent = records[parent].parent


def _blocked(
    record: OperationRecord,
    head: tuple[str, date] | None,
    known: dict[str, tuple[str, str, str | None]],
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
    can_choose: bool


def inspect_pending_versions(session: VaultSession) -> list[PendingSyncReview]:
    with session.mutex:
        session.ensure_open()
        with session.engine.connect() as connection:
            if not connection.exec_driver_sql(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='lan_sync_pending'"
            ).first():
                return []
            rows = connection.exec_driver_sql(
                """SELECT version,entity,reason,packet FROM lan_sync_pending
                ORDER BY CASE reason WHEN 'conflict' THEN 0 WHEN 'resolved' THEN 2 ELSE 1 END,
                    packet,entity,version"""
            ).all()
            by_packet: dict[str, dict[str, OperationRecord]] = {}
            local: dict[str, Operation | None] = {}
            pending = []
            for row in rows:
                version, entity, reason, packet = row.version, row.entity, row.reason, row.packet
                if packet not in by_packet:
                    blob: bytes = connection.execute(
                        text("SELECT payload FROM lan_sync_packets WHERE digest=:id"),
                        {"id": packet},
                    ).scalar_one()
                    by_packet[packet] = {
                        record.operation.revision_id: record
                        for record in read_sync_packet(blob)[0].history
                    }
                record = by_packet[packet][version]
                if entity not in local:
                    found = connection.execute(
                        text(
                            "SELECT 1 FROM entities WHERE id=:id AND book_id=:book "
                            "AND kind='operation'"
                        ),
                        {"id": entity, "book": session.book_id},
                    ).first()
                    local[entity] = (
                        session.read_operation_history(connection, entity)[-1] if found else None
                    )
                pending.append(
                    PendingSyncReview(
                        _REASONS[reason], record.operation, local[entity], reason == "conflict"
                    )
                )
            return pending


def retry_pending_versions(session: VaultSession) -> SyncSummary:
    with session.mutex:
        session.ensure_open()
        with session.engine.connect() as connection:
            if not connection.exec_driver_sql(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='lan_sync_packets'"
            ).first():
                return SyncSummary(0, 0, {})
            packets = connection.exec_driver_sql(
                """SELECT payload FROM lan_sync_packets b WHERE EXISTS (
                    SELECT 1 FROM lan_sync_pending p
                    WHERE p.packet=b.digest AND p.reason<>'resolved'
                ) ORDER BY b.rowid"""
            )
            payloads = [bytes(row.payload) for row in packets]
        applied = known = 0
        pending: dict[str, int] = {}
        for payload in payloads:
            result = receive_versions(session, payload)
            applied += result.applied
            known += result.known
            pending = result.pending
        return SyncSummary(applied, known, pending)


def choose_sync_version(
    session: VaultSession, incoming_id: str, expected: str, *, take_incoming: bool
) -> str:
    """Фиксирует подтверждённое решение и сохраняет обе исходные ветви."""
    with session.mutex:
        session.ensure_open()
        with session.engine.begin() as connection:
            _prepare_inbox(connection)
            row = connection.execute(
                text("""SELECT p.entity,p.reason,b.payload FROM lan_sync_pending p
                    JOIN lan_sync_packets b ON b.digest=p.packet WHERE p.version=:id"""),
                {"id": incoming_id},
            ).first()
            if row is None or row.reason != "conflict":
                raise ValidationError("Конфликт уже изменился. Откройте список заново.")
            current = session.read_operation_history(connection, row.entity)[-1]
            if current.revision_id != expected:
                raise ValidationError("Местная версия уже изменилась. Сравните записи заново.")
            copy, _ = read_sync_packet(row.payload)
            if copy.origin != shared_book_id(connection, session.book_id):
                raise ValidationError("Пакет относится к другой книге.")
            records = {record.operation.revision_id: record for record in copy.history}
            incoming = records[incoming_id].operation
            if incoming.draft.kind.value == "opening" or current.draft.kind.value == "opening":
                raise ValidationError("Начальные остатки требуют ручной сверки.")
            closed = _closed_months(connection, session.book_id)
            if any(
                item.draft.occurred_on.isoformat()[:7] in closed for item in (current, incoming)
            ):
                raise ValidationError("Сначала явно откройте затронутый месяц в разделе «Периоды».")
            selected = incoming if take_incoming else current
            merged = replace(selected, revision_id=str(uuid4()))
            first, second = sorted((current.revision_id, incoming_id))
            session.add_copied_operation(
                connection,
                merged,
                current.revision_id,
                utc_now(),
                validate_state=True,
                resolving=True,
            )
            save_choice(connection, SyncChoice(merged.revision_id, current.id, first, second))
            parent: str | None = incoming_id
            while parent is not None:
                updated = connection.execute(
                    text(
                        "UPDATE lan_sync_pending SET reason='resolved' "
                        "WHERE version=:id AND entity=:entity"
                    ),
                    {"id": parent, "entity": current.id},
                )
                if not updated.rowcount:
                    break
                parent = records[parent].parent
    return "Решение сохранено. Оно будет передано при следующем обмене."
