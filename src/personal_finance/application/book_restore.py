"""Проверка и восстановление базового пакета в новую книгу Windows."""

from collections import defaultdict, deque
from dataclasses import dataclass
from datetime import UTC, date, datetime
from pathlib import Path
from struct import unpack_from
from uuid import UUID

from sqlalchemy import text
from sqlalchemy.exc import SQLAlchemyError

from personal_finance.application.book_transfer import (
    _ANDROID_ACCOUNT_KINDS,
    _CURRENCIES,
    FEE_SIGNATURE,
    MAX_BYTES,
    MAX_ROWS,
    SIGNATURE,
)
from personal_finance.application.sync_choices import SyncChoice
from personal_finance.application.vault import VaultSession, create_vault
from personal_finance.domain.errors import ValidationError
from personal_finance.domain.ledger import Operation, OperationDraft, OperationKind, OperationPart
from personal_finance.domain.models import CategoryKind, Currency, Money, validate_name

_WINDOWS_ACCOUNT_KINDS = {android: windows for windows, android in _ANDROID_ACCOUNT_KINDS.items()}


@dataclass(frozen=True, slots=True)
class CatalogRecord:
    kind: str
    entity_id: str
    revision_id: str
    fields: dict[str, str | None]


@dataclass(frozen=True, slots=True)
class OperationRecord:
    operation: Operation
    parent: str | None
    recorded_at: str | None


@dataclass(frozen=True, slots=True)
class BookCopy:
    origin: str
    name: str
    catalog: tuple[CatalogRecord, ...]
    history: tuple[OperationRecord, ...]


class _Reader:
    def __init__(self, data: bytes | bytearray) -> None:
        self.with_fees = data.startswith(FEE_SIGNATURE)
        if not len(SIGNATURE) <= len(data) <= MAX_BYTES or not (
            self.with_fees or data.startswith(SIGNATURE)
        ):
            raise ValidationError("Формат или размер пакета книги недопустим.")
        self.data = memoryview(data)
        self.position = len(SIGNATURE)

    @property
    def remaining(self) -> int:
        return len(self.data) - self.position

    def take(self, count: int) -> memoryview:
        if not 0 <= count <= self.remaining:
            raise ValidationError("Пакет книги прервался до конца записи.")
        start = self.position
        self.position += count
        return self.data[start : self.position]

    def count(self, maximum: int = MAX_ROWS) -> int:
        count = int.from_bytes(self.take(4), "big")
        if not 0 <= count <= min(maximum, self.remaining):
            raise ValidationError("Недопустимое число записей в пакете книги.")
        return count

    def string(self, maximum: int) -> str:
        value = bytes(self.take(self.count(maximum * 4))).decode("utf-8", errors="strict")
        if len(value.encode("utf-16-le")) // 2 > maximum:
            raise ValidationError("В пакете книги слишком длинное текстовое поле.")
        return value

    def name(self, maximum: int) -> str:
        value = self.string(maximum)
        if validate_name(value) != value:
            raise ValidationError("В пакете книги есть недопустимое название.")
        return value

    def optional_id(self) -> str | None:
        identifier = UUID(bytes=bytes(self.take(16)))
        return str(identifier) if identifier.int else None

    def identifier(self) -> str:
        value = self.optional_id()
        if value is None:
            raise ValidationError("В пакете отсутствует идентификатор записи.")
        return value

    def integer(self) -> int:
        return int(unpack_from(">q", self.take(8))[0])


def read_book_copy(
    data: bytes | bytearray, decisions: dict[str, SyncChoice] | None = None
) -> BookCopy:
    """Разбирает пакет до выбора каталога и открытия хранилища."""
    try:
        reader = _Reader(data)
        origin = reader.identifier()
        title = reader.name(100)
        catalog, currencies, known_revisions = _read_catalog(reader)
        history = _read_history(reader, currencies, known_revisions, decisions or {})
        if reader.remaining:
            raise ValidationError("После книги в пакете обнаружены лишние данные.")
        return BookCopy(origin, title, tuple(catalog), tuple(history))
    except (ValueError, KeyError, OverflowError) as exc:
        raise ValidationError(
            "Пакет книги содержит несовместимые или повреждённые записи."
        ) from exc


def _read_catalog(
    reader: _Reader,
) -> tuple[list[CatalogRecord], dict[str, str], set[str]]:
    records: list[CatalogRecord] = []
    identifiers: set[str] = set()
    revisions: set[str] = set()
    currencies: dict[str, str] = {}
    banks: set[str] = set()
    categories: dict[str, CatalogRecord] = {}

    for kind, width in (("institution", 100), ("account", 100), ("category", 80)):
        for _ in range(reader.count()):
            entity, revision = reader.identifier(), reader.identifier()
            if entity in identifiers or revision in revisions:
                raise ValidationError("В справочнике повторяется идентификатор.")
            identifiers.add(entity)
            revisions.add(revision)
            fields: dict[str, str | None] = {"name": reader.name(width)}
            if kind == "account":
                account_kind = _WINDOWS_ACCOUNT_KINDS[reader.string(16)]
                bank = reader.optional_id()
                currency = reader.string(3)
                valid_bank = bank is None or (bank in banks and account_kind != "cash")
                if not valid_bank or currency not in _CURRENCIES:
                    raise ValidationError("В пакете есть несовместимый счёт или валюта.")
                fields.update(kind=account_kind, institution_id=bank, currency=currency)
                currencies[entity] = currency
            elif kind == "category":
                fields.update(
                    kind=CategoryKind(reader.string(7)).value, parent_id=reader.optional_id()
                )
            record = CatalogRecord(kind, entity, revision, fields)
            if kind == "category":
                categories[entity] = record
            else:
                records.append(record)
            if kind == "institution":
                banks.add(entity)

    children: dict[str, list[str]] = defaultdict(list)
    roots: deque[str] = deque()
    for identifier, category in categories.items():
        parent = category.fields["parent_id"]
        if parent is None:
            roots.append(identifier)
            continue
        if parent not in categories or categories[parent].fields["kind"] != category.fields["kind"]:
            raise ValidationError("В пакете категории нет совместимой родительской категории.")
        children[parent].append(identifier)
    written = 0
    while roots:
        identifier = roots.popleft()
        records.append(categories[identifier])
        roots.extend(children[identifier])
        written += 1
    if written != len(categories):
        raise ValidationError("В категориях пакета обнаружена циклическая ссылка.")
    return records, currencies, revisions


def _read_history(
    reader: _Reader,
    currencies: dict[str, str],
    known_revisions: set[str],
    decisions: dict[str, SyncChoice],
) -> list[OperationRecord]:
    versions: dict[str, Operation] = {}
    heads: dict[str, Operation] = {}
    result: list[OperationRecord] = []
    for _ in range(reader.count()):
        identifier, revision = reader.identifier(), reader.identifier()
        parent = reader.optional_id()
        flag = reader.take(1)[0]
        if flag not in (0, 1) or revision in known_revisions:
            raise ValidationError("Недопустимая версия операции.")
        known_revisions.add(revision)
        stamp = reader.string(40)
        recorded = None
        if stamp:
            instant = datetime.fromisoformat(stamp)
            if instant.tzinfo is None:
                raise ValidationError("Время версии должно содержать часовой пояс.")
            recorded = (
                instant.astimezone(UTC).isoformat(timespec="microseconds").replace("+00:00", "Z")
            )
        elif parent is not None:
            raise ValidationError("В пакете не указано время исправления операции.")
        kind = OperationKind(reader.string(8))
        when = date.fromisoformat(reader.string(10))
        if when.year < 1900:
            raise ValidationError("Дата операции выходит за пределы формата переноса.")
        account, code = reader.identifier(), reader.string(3)
        if currencies.get(account) != code:
            raise ValidationError("Валюта операции не совпадает с валютой счёта.")
        currency = Currency(code, 2)
        amount = Money(reader.integer(), currency)
        note = reader.string(200)
        destination, category = reader.optional_id(), reader.optional_id()
        if destination is not None and currencies.get(destination) != code:
            raise ValidationError("Валюты счетов перевода не совпадают.")
        parts = tuple(
            OperationPart(reader.identifier(), Money(reader.integer(), currency))
            for _ in range(reader.count(100))
        )
        refund_of, refund_version = reader.optional_id(), reader.optional_id()
        fee, fee_category = (
            (reader.integer(), reader.optional_id()) if reader.with_fees else (0, None)
        )
        draft = OperationDraft(
            kind,
            when,
            account,
            amount,
            category,
            destination,
            Money(fee, currency),
            fee_category,
            note=note,
            parts=parts,
            refund_of=refund_of,
            refund_of_revision_id=refund_version,
        )
        previous = heads.get(identifier)
        if previous is None:
            if parent is not None or flag:
                raise ValidationError("В пакете отсутствует исходная запись операции.")
        elif previous.revision_id != parent:
            raise ValidationError("Нарушена последовательность исправлений операции.")
        choice = decisions.get(revision)
        if choice is not None:
            if (
                choice.entity != identifier
                or parent not in choice.parents
                or kind == OperationKind.OPENING
            ):
                raise ValidationError("Решение не соответствует исходным версиям.")
        elif previous is not None and (
            previous.is_deleted or (draft == previous.draft) != bool(flag)
        ):
            raise ValidationError("Нарушена последовательность исправлений операции.")
        if refund_version is not None:
            expense = versions.get(refund_version)
            if expense is None or expense.id != refund_of or expense.is_deleted:
                raise ValidationError("В пакете отсутствует указанная версия исходного расхода.")
        operation = Operation(identifier, revision, draft, bool(flag))
        result.append(OperationRecord(operation, parent, recorded))
        heads[identifier] = operation
        versions[revision] = operation
    return result


def restore_book_copy(
    destination: Path, password: str, data: bytes | bytearray, *, expected_name: str
) -> tuple[VaultSession, str]:
    copy = read_book_copy(data)
    if copy.name != expected_name:
        raise ValidationError("Название книги изменилось после подтверждения.")

    def prepare(session: VaultSession) -> None:
        for record in copy.catalog:
            session.add_copied_catalog_record(
                record.kind, record.fields, record.entity_id, record.revision_id
            )
        with session.mutex, session.engine.begin() as connection:
            for revision in copy.history:
                session.add_copied_operation(
                    connection, revision.operation, revision.parent, revision.recorded_at
                )
            connection.exec_driver_sql(
                "CREATE TABLE lan_book_origin (source_book TEXT PRIMARY KEY NOT NULL) STRICT"
            )
            connection.execute(
                text("INSERT INTO lan_book_origin (source_book) VALUES (:origin)"),
                {"origin": copy.origin},
            )

    try:
        return create_vault(destination, copy.name, password, prepare=prepare)
    except SQLAlchemyError as exc:
        raise ValidationError("Связи записей пакета несовместимы с книгой Windows.") from exc
