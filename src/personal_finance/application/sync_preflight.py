"""Проверка состава открытой книги перед первым переносом между платформами."""

from sqlalchemy import Connection, text
from sqlalchemy.engine import ScalarResult

from personal_finance.application.vault import VaultSession
from personal_finance.domain.errors import ValidationError

_BASE_TABLES = frozenset(
    {
        "alembic_version",
        "account_revisions",
        "account_kind_details",
        "books",
        "category_revisions",
        "change_groups",
        "change_log",
        "command_receipts",
        "currencies",
        "entities",
        "entity_revisions",
        "institution_revisions",
        "ledger_accounts",
        "local_state",
        "lan_book_origin",
        "operation_parts",
        "operation_revisions",
        "postings",
        "replicas",
        "revision_heads",
        "revision_parents",
    }
)
TAG_SECTION = "Теги операций"
TAG_CATALOG_SECTION = "Справочник тегов"

_SECTIONS = {
    "bonus_": "Бонусные программы",
    "calendar_": "Регулярные платежи",
    "category_rule_": "Правила категорий",
    "deposit_": "Вклады",
    "filter_": "Сохранённые фильтры",
    "import_": "История импорта",
    "investment_": "Инвестиции",
    "lan_sync_": "Отложенные изменения синхронизации",
    "ocr_": "Данные и настройки распознавания",
    "operation_tag": TAG_SECTION,
    "period_": "Периоды",
    "planning_": "Бюджеты, цели и календари",
    "reconciliation": "Сверка остатков",
    "tag_": TAG_CATALOG_SECTION,
}


def inspect_book_transfer(connection: Connection) -> tuple[int, int, set[str]] | None:
    tables: ScalarResult[str] = connection.execute(
        text("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name")
    ).scalars()
    names = tuple(name for name in tables if not name.startswith("sqlite_"))
    if "operation_revisions" not in names:
        return None

    counts = connection.execute(
        text(
            "SELECT count(DISTINCT version.entity_id) AS operations, count(*) AS changes "
            "FROM operation_revisions AS operation "
            "JOIN entity_revisions AS version ON version.id = operation.revision_id"
        )
    ).one()
    sections = set()
    if connection.exec_driver_sql(
        "SELECT 1 FROM account_revisions WHERE currency NOT IN ('RUB','USD','EUR','CNY') LIMIT 1"
    ).first():
        sections.add("Валюты вне базового набора")
    quote = connection.dialect.identifier_preparer.quote_identifier
    for name in names:
        if name in _BASE_TABLES:
            continue
        if connection.exec_driver_sql(f"SELECT 1 FROM {quote(name)} LIMIT 1").first():
            section = next(
                (value for prefix, value in _SECTIONS.items() if name.startswith(prefix)),
                "Дополнительные данные книги",
            )
            sections.add(section)

    # Только привязки к версиям операций меняют содержимое передаваемой истории.
    if TAG_SECTION in sections:
        sections.discard(TAG_CATALOG_SECTION)
    return counts.operations, counts.changes, sections


def book_transfer_exclusions(session: VaultSession) -> frozenset[str]:
    with session.mutex:
        session.ensure_open()
        with session.engine.connect() as connection:
            inspection = inspect_book_transfer(connection)
    if inspection is None:
        raise ValidationError("В открытой книге нет финансового журнала для переноса.")
    return frozenset(inspection[2])


def describe_book_transfer(session: VaultSession) -> str:
    with session.mutex:
        session.ensure_open()
        with session.engine.connect() as connection:
            inspection = inspect_book_transfer(connection)
    if inspection is None:
        return "В открытой книге нет финансового журнала для переноса."
    operations, changes, sections = inspection
    summary = f"Операций в журнале, включая отменённые: {operations}. Версий: {changes}."
    if sections:
        listed = ", ".join(sorted(sections))
        return f"{summary}\nЗа пределами базового переноса: {listed}."
    return f"{summary}\nСостав ограничен основным журналом и справочниками."
