"""Первый перенос открытой книги Windows в переносимое представление."""

from collections import defaultdict, deque
from dataclasses import replace
from struct import pack
from uuid import UUID, uuid4

from sqlalchemy import Connection, text
from sqlalchemy.engine import ScalarResult

from personal_finance.application.sync_choices import encode_choices, read_choices
from personal_finance.application.sync_preflight import TAG_SECTION, inspect_book_transfer
from personal_finance.application.vault import VaultSession
from personal_finance.domain.errors import ValidationError
from personal_finance.domain.ledger import Operation, OperationKind
from personal_finance.infrastructure.persistence.catalog_repository import account_kind_sql

SIGNATURE = b"CROWN-LAN-BOOK\x01"
FEE_SIGNATURE = b"CROWN-LAN-BOOK\x02"
MAX_BYTES = 8 * 1024 * 1024
MAX_ROWS = 100_000
_CURRENCIES = frozenset({"RUB", "USD", "EUR", "CNY"})
_ANDROID_ACCOUNT_KINDS = {
    "debit": "debit_card",
    "savings": "saving",
    "cash": "cash",
    "investment": "brokerage",
    "other": "other",
    "credit_card": "credit_card",
    "deposit": "deposit",
}


class _BookWriter:
    def __init__(self, *, with_fees: bool = False) -> None:
        self.with_fees = with_fees
        self.data = bytearray(FEE_SIGNATURE if with_fees else SIGNATURE)

    def write(self, data: bytes) -> None:
        if len(self.data) + len(data) > MAX_BYTES:
            raise ValidationError("Книга превышает размер одного переноса.")
        self.data.extend(data)

    def count(self, count: int, maximum: int = MAX_ROWS) -> None:
        if not 0 <= count <= maximum:
            raise ValidationError("Книга превышает число записей одного переноса.")
        self.write(pack(">I", count))

    def string(self, value: str, maximum: int) -> None:
        encoded = value.encode("utf-8", errors="strict")
        if len(value.encode("utf-16-le")) // 2 > maximum:
            raise ValidationError("Текстовое поле слишком длинное для Android.")
        self.count(len(encoded), maximum * 4)
        self.write(encoded)

    def identifier(self, value: str | None) -> None:
        if value is None:
            self.write(bytes(16))
            return
        identifier = UUID(value)
        if str(identifier) != value or not identifier.int:
            raise ValidationError("Идентификатор записи несовместим с переносом.")
        self.write(identifier.bytes)

    def integer(self, value: int) -> None:
        self.write(pack(">q", value))


def snapshot_for_android(
    session: VaultSession,
    *,
    synchronizing: bool = False,
    excluded_sections: frozenset[str] | None = None,
) -> bytearray:
    """Снимок в памяти. Вызывающая сторона обязана очистить буфер по завершении."""
    with session.mutex:
        session.ensure_open()
        if session.ledger is None:
            raise ValidationError("В открытой книге нет финансового журнала для переноса.")
        with session.engine.connect() as connection:
            inspection = inspect_book_transfer(connection)
            if inspection is None:
                raise ValidationError("В открытой книге нет финансового журнала для переноса.")
            _, version_count, sections = inspection
            if not synchronizing:
                if excluded_sections is not None and sections != excluded_sections:
                    raise ValidationError(
                        "Состав книги изменился. Проверьте разделы перед переносом заново."
                    )
                if sections and excluded_sections is None:
                    raise ValidationError(
                        "Перенос пока не поддерживает: " + ", ".join(sorted(sections))
                    )
            omit_tags = not synchronizing and TAG_SECTION in (excluded_sections or ())
            session.check_integrity()
            with_fees = (
                connection.exec_driver_sql(
                    "SELECT 1 FROM operation_revisions WHERE fee_minor<>0 LIMIT 1"
                ).first()
                is not None
            )
            writer = _BookWriter(with_fees=with_fees)
            try:
                # Связанный обмен использует точный состав каждой ревизии.
                identifier = (
                    str(uuid4()) if omit_tags else shared_book_id(connection, session.book_id)
                )
                writer.identifier(identifier)
                writer.string(session.name, 100)
                _write_catalog(writer, connection, session.book_id)
                choices = read_choices(connection) if synchronizing else {}
                _write_log(
                    writer, session, connection, version_count, set(choices), omit_tags=omit_tags
                )
                result = encode_choices(writer.data, choices)
                if result is not writer.data:
                    writer.data[:] = bytes(len(writer.data))
                return result
            except BaseException:
                writer.data[:] = bytes(len(writer.data))
                raise


def shared_book_id(connection: Connection, local_id: str) -> str:
    table = connection.exec_driver_sql(
        "SELECT 1 FROM sqlite_master WHERE type='table' AND name='lan_book_origin'"
    ).first()
    if table is None:
        return local_id
    return str(connection.exec_driver_sql("SELECT source_book FROM lan_book_origin").scalar_one())


def _write_catalog(writer: _BookWriter, connection: Connection, book_id: str) -> None:
    accounts = f"p.name,{account_kind_sql(connection)} AS kind,p.institution_id,p.currency"
    for entity, table, columns in (
        ("institution", "institution_revisions", "p.name"),
        ("account", "account_revisions", accounts),
        ("category", "category_revisions", "p.name,p.kind,p.parent_id"),
    ):
        rows = connection.execute(
            text(f"""SELECT e.id,r.id AS revision_id,r.is_deleted,
                e.accepted_revision_id,{columns}
                FROM entities e JOIN entity_revisions r ON r.entity_id=e.id
                JOIN {table} p ON p.revision_id=r.id
                WHERE e.book_id=:book AND e.kind=:kind ORDER BY e.id"""),
            {"book": book_id, "kind": entity},
        ).mappings()
        catalog = rows.fetchmany(MAX_ROWS + 1)
        writer.count(len(catalog))
        bank_names: set[str] = set()
        for row in catalog:
            if row["is_deleted"] or row["revision_id"] != row["accepted_revision_id"]:
                raise ValidationError("Перенос пока не поддерживает историю справочников.")
            writer.identifier(row["id"])
            writer.identifier(row["revision_id"])
            name = row["name"]
            if not name.strip() or name.strip() != name:
                raise ValidationError("В справочнике есть несовместимое название.")
            if entity == "institution":
                normalized = name.casefold()
                if normalized in bank_names:
                    raise ValidationError("В книге несколько банков с одинаковым названием.")
                bank_names.add(normalized)
            writer.string(name, 80 if entity == "category" else 100)
            if entity == "account":
                writer.string(_ANDROID_ACCOUNT_KINDS[row["kind"]], 16)
                writer.identifier(row["institution_id"])
                if row["currency"] not in _CURRENCIES:
                    raise ValidationError("В книге есть валюта, которую Android не поддерживает.")
                writer.string(row["currency"], 3)
            elif entity == "category":
                writer.string(row["kind"], 7)
                writer.identifier(row["parent_id"])


def _write_log(
    writer: _BookWriter,
    session: VaultSession,
    connection: Connection,
    version_count: int,
    decisions: set[str],
    *,
    omit_tags: bool,
) -> None:
    stamps = {
        row.id: row.created_at
        for row in connection.execute(
            text("""SELECT r.id,r.created_at FROM entity_revisions r JOIN entities e
                ON e.id=r.entity_id WHERE e.book_id=:book AND e.kind='operation'"""),
            {"book": session.book_id},
        )
    }
    by_id: dict[str, tuple[Operation, str | None]] = {}
    operation_ids: ScalarResult[str] = connection.execute(
        text("SELECT id FROM entities WHERE book_id=:book AND kind='operation' ORDER BY id"),
        {"book": session.book_id},
    ).scalars()
    for operation_id in operation_ids:
        parent = None
        for operation in session.read_operation_history(connection, operation_id):
            by_id[operation.revision_id] = (operation, parent)
            parent = operation.revision_id
    if len(by_id) != version_count or by_id.keys() != stamps.keys():
        raise ValidationError("Не удалось получить полную историю операций.")

    remaining: dict[str, int] = {}
    followers: dict[str, list[str]] = defaultdict(list)
    ready: deque[str] = deque()
    for identifier, (operation, parent) in by_id.items():
        required = {value for value in (parent, operation.draft.refund_of_revision_id) if value}
        if not required <= by_id.keys():
            raise ValidationError("В истории отсутствует версия, на которую ссылается операция.")
        remaining[identifier] = len(required)
        if not required:
            ready.append(identifier)
        for dependency in required:
            followers[dependency].append(identifier)

    retained: dict[str, Operation] = {}
    versions: list[tuple[Operation, Operation | None, str]] = []
    while ready:
        identifier = ready.popleft()
        operation, parent = by_id[identifier]
        previous = retained[parent] if parent else None
        if omit_tags:
            draft = operation.draft
            refund_revision = draft.refund_of_revision_id
            projected = replace(
                draft,
                tag_ids=(),
                refund_of_revision_id=retained[refund_revision].revision_id
                if refund_revision
                else None,
            )
            operation = replace(operation, draft=projected)
        if (
            omit_tags
            and previous
            and operation.draft == previous.draft
            and operation.is_deleted == previous.is_deleted
        ):
            # Правка только тегов исчезает из копии. Ссылки идут к ближайшей сохранённой версии.
            retained[identifier] = previous
        else:
            retained[identifier] = operation
            versions.append((operation, previous, stamps[identifier]))
        for follower in followers[identifier]:
            remaining[follower] -= 1
            if not remaining[follower]:
                ready.append(follower)
    if len(retained) != len(by_id):
        raise ValidationError("В журнале обнаружены циклические ссылки между версиями.")
    writer.count(len(versions))
    for operation, previous, recorded_at in versions:
        _write_version(
            writer, operation, previous, recorded_at, resolved=operation.revision_id in decisions
        )


def _write_version(
    writer: _BookWriter,
    item: Operation,
    previous: Operation | None,
    recorded_at: str,
    *,
    resolved: bool = False,
) -> None:
    draft = item.draft
    if draft.tag_ids:
        raise ValidationError(
            "В истории операций есть теги. Синхронизация такой истории пока недоступна. "
            "Можно отправить отдельную копию журнала без тегов."
        )
    if not 1900 <= draft.occurred_on.year <= 9999:
        raise ValidationError("В книге есть дата за пределами календаря Android.")
    if previous is not None and (
        draft.kind == OperationKind.OPENING
        or previous.draft.kind == OperationKind.OPENING
        or previous.draft.amount.currency != draft.amount.currency
        or (not resolved and (previous.is_deleted or (draft == previous.draft) != item.is_deleted))
    ):
        raise ValidationError("В книге есть исправление, которое Android не поддерживает.")
    if previous is None and item.is_deleted:
        raise ValidationError("У отменённой операции отсутствует исходная запись.")
    writer.identifier(item.id)
    writer.identifier(item.revision_id)
    writer.identifier(previous.revision_id if previous else None)
    writer.write(bytes([int(item.is_deleted)]))
    writer.string(recorded_at, 40)
    writer.string(draft.kind.value, 8)
    writer.string(draft.occurred_on.isoformat(), 10)
    writer.identifier(draft.account_id)
    writer.string(draft.amount.currency.code, 3)
    writer.integer(draft.amount.minor)
    writer.string(draft.note, 200)
    writer.identifier(draft.destination_account_id)
    writer.identifier(draft.category_id)
    writer.count(len(draft.parts), 100)
    for part in draft.parts:
        writer.identifier(part.category_id)
        writer.integer(part.amount.minor)
    writer.identifier(draft.refund_of)
    writer.identifier(draft.refund_of_revision_id)
    if writer.with_fees:
        writer.integer(draft.fee.minor)
        writer.identifier(draft.fee_category_id)
