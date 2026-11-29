package ru.crown.finance.ledger

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

// Все поддержанные здесь валюты имеют две дробные цифры.
internal enum class MoneyCurrency(val symbol: String, val title: String) {
    RUB("₽", "Российский рубль"),
    USD("USD", "Доллар США"),
    EUR("EUR", "Евро"),
    CNY("CNY", "Китайский юань");

    companion object {
        fun fromCode(code: String) = requireNotNull(entries.firstOrNull { it.name == code }) {
            "Неизвестная валюта счёта"
        }
    }
}

internal fun checkOperationCurrencies(
    operation: Operation,
    accounts: Map<String, MoneyCurrency>,
    previous: Operation? = null,
    purchase: Operation? = null,
) {
    fun currency(id: String) = requireNotNull(accounts[id]) { "Выберите счета из открытой книги" }
    val origin = currency(operation.accountId)
    operation.destinationId?.let {
        require(currency(it) == origin) { "Выберите счета в одной валюте" }
    }
    if (previous != null) {
        require(currency(previous.accountId) == origin) { "Нельзя изменить валюту существующей операции" }
    }
    if (purchase != null) {
        require(currency(purchase.accountId) == origin) { "Валюта возврата должна совпадать с валютой покупки" }
    }
}

internal val accountCurrenciesMigration = object : Migration(15, 16) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE ledger_accounts ADD COLUMN currency TEXT NOT NULL DEFAULT 'RUB'")
    }
}
