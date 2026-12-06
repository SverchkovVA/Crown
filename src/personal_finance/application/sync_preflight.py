"""Проверка состава открытой книги перед первым переносом между платформами."""

from sqlalchemy import Connection, text

from personal_finance.application.vault import VaultSession

_BASE_TABLES = frozenset(
    {
        "alembic_version",
        "account_revisions",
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
    "operation_tag": "Теги операций",
    "period_": "Периоды",
    "planning_": "Бюджеты, цели и календари",
    "reconciliation": "Сверка остатков",
    "tag_": "Теги операций",
}


def inspect_book_transfer(connection: Connection) -> tuple[int, int, set[str]] | None:
    tables = connection.execute(
        text("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name")
    ).scalars()
    names = tuple(name for name in tables if not name.startswith("sqlite_"))
    if "operation_revisions" not in names:
        return None

    operations, changes = connection.execute(
        text(
            "SELECT count(DISTINCT version.entity_id), count(*) "
            "FROM operation_revisions AS operation "
            "JOIN entity_revisions AS version ON version.id = operation.revision_id"
        )
    ).one()
    sections = set()
    if connection.exec_driver_sql(
        "SELECT 1 FROM operation_revisions WHERE fee_category_id IS NOT NULL LIMIT 1"
    ).first():
        sections.add("Категории комиссий")
    if connection.exec_driver_sql(
        "SELECT 1 FROM account_revisions "
        "WHERE currency NOT IN ('RUB','USD','EUR','CNY') LIMIT 1"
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

    return operations, changes, sections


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

            raise VaultError("В истории найдены непринятые финансовые ветви.")
        return list(reversed(chain))

    def history(self, operation_id: str) -> list[Operation]:
        require_identifier(operation_id)
        with self._mutex, self._engine.connect() as connection:
            return self._history(connection, operation_id)

    def _current_operations(self, connection: Connection) -> list[Operation]:
        rows = connection.execute(
            text(
                self._select() + " AND r.id=e.accepted_revision_id "
                "ORDER BY p.occurred_on DESC,r.created_at DESC,e.id"
            ),
            {"book": self._book_id},
        ).mappings()
        return [self._record(connection, row) for row in rows]

    def refund_candidates(
        self,
        *,
        excluding_refund_id: str | None = None,
    ) -> list[RefundCandidate]:
        if not self.supports_refunds:
            raise ValidationError("Для возвратов создайте копию и восстановите её в новую папку.")
        if excluding_refund_id is not None:
            require_identifier(excluding_refund_id)
        with self._mutex, self._engine.connect() as connection:
            return calculate_refund_candidates(
                self._current_operations(connection),
                excluding_refund_id=excluding_refund_id,
            )

    def _require_refund_source(
        self,
        connection: Connection,
        draft: OperationDraft,
        *,
