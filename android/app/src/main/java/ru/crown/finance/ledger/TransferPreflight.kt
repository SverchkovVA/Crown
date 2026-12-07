package ru.crown.finance.ledger

import androidx.sqlite.db.SupportSQLiteDatabase

private val baseTables = setOf(
    "android_metadata", "book_identity", "catalog_events", "ledger_accounts",
    "ledger_banks", "ledger_categories", "ledger_operations", "ledger_revisions",
    "lan_book_origin", "lan_catalog_origin", "lan_operation_origin",
    "room_master_table", "room_table_modification_log", "sqlite_sequence",
)

private val extraSections = mapOf(
    "bonus_" to "Бонусные программы",
    "book_period_" to "Периоды",
    "book_reconciliations" to "Сверка остатков",
    "calendar_" to "Регулярные платежи",
    "category_rule_" to "Правила категорий",
    "deposit_" to "Вклады",
    "filter_" to "Сохранённые фильтры",
    "investment_" to "Инвестиции",
    "lan_sync_" to "Отложенные изменения синхронизации",
    "planning_" to "Бюджеты, цели и календари",
    "statement_receipts" to "История импорта",
    "tag_" to "Теги операций",
)

internal fun describeTransfer(db: SupportSQLiteDatabase): String {
    val counts = db.query(
        "SELECT (SELECT count(*) FROM ledger_operations), (SELECT count(*) FROM ledger_revisions)"
    ).use { rows ->
        check(rows.moveToFirst())
        rows.getLong(0) to rows.getLong(1)
    }
    val sections = unsupportedTransferSections(db)
    val (operations, amendments) = counts
    val summary = "Операций в журнале, включая отменённые: $operations. Версий: ${operations + amendments}."
    return if (sections.isEmpty()) {
        "$summary\nСостав ограничен основным журналом и справочниками."
    } else {
        "$summary\nЗа пределами базового переноса: ${sections.sorted().joinToString()}."
    }
}

internal fun unsupportedTransferSections(db: SupportSQLiteDatabase): Set<String> {
    val tables = db.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { rows ->
        buildList { while (rows.moveToNext()) add(rows.getString(0)) }
    }
    return buildSet {
        for (table in tables) {
            if (table in baseTables || table.startsWith("sqlite_")) continue
            val quoted = table.replace("\"", "\"\"")
            val populated = db.query("SELECT 1 FROM \"$quoted\" LIMIT 1").use { it.moveToFirst() }
            if (populated) {
                val section = extraSections.entries.firstOrNull { table.startsWith(it.key) }?.value
                add(section ?: "Дополнительные данные книги")
            }
        }
    }
}
