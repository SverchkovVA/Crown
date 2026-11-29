package ru.crown.finance.ui

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import ru.crown.finance.ledger.*
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale
import java.util.UUID

@Composable
internal fun InvestmentIdentityForm(
    version: InvestmentVersion?, accounts: List<Account>, commands: BookCommands,
    close: () -> Unit, save: (InvestmentPosition) -> Unit,
) {
    val previous = remember(version) { version?.position() }
    var account by remember { mutableStateOf(previous?.accountId ?: accounts.firstOrNull()?.id) }
    var kind by remember { mutableStateOf(previous?.kind ?: SecurityKind.Stock) }
    var name by remember { mutableStateOf(previous?.name.orEmpty()) }
    var code by remember { mutableStateOf(previous?.code.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    Editor(if (previous == null) "Новая инвестиционная позиция" else "Карточка позиции", commands, error, close, "Сохранить позицию", submit = {
        val selected = account
        if (selected == null || name.isBlank() || code.isBlank()) {
            error = "Выберите счёт и введите название и код"
        } else {
            save(InvestmentPosition(selected, code.trim().uppercase(Locale.ROOT), name.trim(), kind, previous?.events.orEmpty(), previous?.prices.orEmpty()))
        }
    }) {
        if (previous == null) {
            Choice("Брокерский счёт", account, accounts.map(Account::id), { id -> accounts.first { it.id == id }.name }, !commands.busy) { account = it }
            Choice("Вид бумаги", kind, SecurityKind.entries, SecurityKind::title, !commands.busy) { kind = it }
        } else Text(previous.kind.title)
        Entry(code, { code = it.take(32); error = null }, "Код бумаги", commands.busy)
        Entry(name, { name = it.take(100); error = null }, "Название бумаги", commands.busy)
    }
}

private enum class PositionAction(val title: String) {
    Buy("Покупка"), Sell("Продажа"), Redeem("Погашение"),
    Dividend("Дивиденды"), Coupon("Купон"), Split("Дробление"), Amortize("Частичное погашение");

    val trade get() = this in listOf(Buy, Sell, Redeem)
    val payout get() = this == Dividend || this == Coupon
}

private fun PositionEvent.action() = when (this) {
    is PositionEvent.Trade -> when (kind) {
        TradeKind.Buy -> PositionAction.Buy
        TradeKind.Sell -> PositionAction.Sell
        TradeKind.Redeem -> PositionAction.Redeem
    }
    is PositionEvent.Distribution -> if (coupon) PositionAction.Coupon else PositionAction.Dividend
    is PositionEvent.Split -> PositionAction.Split
    is PositionEvent.Amortization -> PositionAction.Amortize
}

private data class EventFields(
    val quantity: String = "",
    val amount: String = "",
    val fee: String = "",
    val accrued: String = "",
    val multiplier: String = "",
    val nominalBefore: String = "",
    val nominalAfter: String = "",
) {
    companion object {
        fun from(event: PositionEvent?) = when (event) {
            is PositionEvent.Trade -> EventFields(event.quantity.toString(), amountText(event.amount), amountText(event.fee), event.accruedInterest?.let(::amountText).orEmpty())
            is PositionEvent.Distribution -> EventFields(amount = amountText(event.received))
            is PositionEvent.Split -> EventFields(multiplier = event.multiplier.toString())
            is PositionEvent.Amortization -> EventFields(
                quantity = event.quantity.toString(), nominalBefore = amountText(event.nominalBefore), nominalAfter = amountText(event.nominalAfter),
            )
            null -> EventFields()
        }
    }
}

@Composable
internal fun InvestmentEventForm(
    position: InvestmentPosition, existing: PositionEvent?, currency: MoneyCurrency,
    month: YearMonth, commands: BookCommands, close: () -> Unit, save: (List<PositionEvent>) -> Unit,
) {
    val bond = position.kind == SecurityKind.Bond
    val actions = remember(position.kind) {
        when (position.kind) {
            SecurityKind.Stock -> listOf(PositionAction.Buy, PositionAction.Sell, PositionAction.Dividend, PositionAction.Split)
            SecurityKind.Fund -> listOf(PositionAction.Buy, PositionAction.Sell, PositionAction.Dividend)
            SecurityKind.Bond -> listOf(PositionAction.Buy, PositionAction.Sell, PositionAction.Redeem, PositionAction.Coupon, PositionAction.Amortize)
        }
    }
    var type by remember { mutableStateOf(existing?.action() ?: PositionAction.Buy) }
    val initialDate = existing?.date?.format(datePattern) ?: defaultDate(month)
    var date by remember { mutableStateOf(initialDate) }
    var order by remember { mutableStateOf(existing?.sequence?.toString().orEmpty()) }
    var fields by remember { mutableStateOf(EventFields.from(existing)) }
    var error by remember { mutableStateOf<String?>(null) }
    var remove by remember { mutableStateOf(false) }
    val retained = remember(position.events, existing) { position.events.filterNot { it.id == existing?.id } }
    fun parse(): PositionEvent {
        val whenAt = requireNotNull(dateValue(date)) { "Введите дату в формате ДД.ММ.ГГГГ" }
        val tail = retained.filter { it.date == whenAt }.maxOfOrNull(PositionEvent::sequence) ?: 0
        val next = if (order.isBlank()) Math.addExact(tail, 1) else requireNotNull(order.toLongOrNull()) { "Проверьте порядок за день" }
        val id = existing?.id ?: UUID.randomUUID().toString()
        fun quantity() = requireNotNull(fields.quantity.toLongOrNull()?.takeIf { it > 0 }) { "Введите целое количество бумаг" }
        fun amount(text: String, label: String) = requireNotNull(parseMinor(text)) { "Проверьте поле «$label»" }
        fun optional(text: String, label: String) = if (text.isBlank()) 0L else amount(text, label)
        return when (type) {
            PositionAction.Buy, PositionAction.Sell, PositionAction.Redeem -> {
                val kind = if (type == PositionAction.Buy) TradeKind.Buy else if (type == PositionAction.Sell) TradeKind.Sell else TradeKind.Redeem
                PositionEvent.Trade(id, whenAt, next, kind, quantity(), amount(fields.amount, "Сумма сделки"),
                    optional(fields.fee, "Комиссия"), if (bond) optional(fields.accrued, "НКД") else null)
            }
            PositionAction.Coupon, PositionAction.Dividend -> PositionEvent.Distribution(
                id, whenAt, next, amount(fields.amount, "Получено"), type == PositionAction.Coupon,
            )
            PositionAction.Split -> PositionEvent.Split(id, whenAt, next,
                requireNotNull(fields.multiplier.toLongOrNull()) { "Введите коэффициент дробления" })
            PositionAction.Amortize -> PositionEvent.Amortization(id, whenAt, next, quantity(),
                amount(fields.nominalBefore, "Прежний номинал"), amount(fields.nominalAfter, "Новый номинал"))
        }
    }

    Editor(if (existing == null) "Новое событие" else "Изменить событие", commands, error, close, "Сохранить событие", submit = {
        try { save(retained + parse()) }
        catch (problem: IllegalArgumentException) { error = problem.message ?: "Проверьте событие" }
        catch (_: ArithmeticException) { error = "Проверьте порядок за день" }
    }) {
        Choice("Событие", type, actions, PositionAction::title, !commands.busy) {
            if (it != type) fields = EventFields()
            type = it
            error = null
        }
        DateEntry(date, { date = it; error = null }, "Дата события", commands.busy)
        Entry(order, { order = it.take(19); error = null }, "Порядок за день (необязательно)", commands.busy, KeyboardType.Number)
        if (type.trade || type == PositionAction.Amortize) {
            Entry(fields.quantity, { fields = fields.copy(quantity = it.take(19)) }, "Количество бумаг", commands.busy, KeyboardType.Number)
        }
        val symbol = currency.symbol
        if (type.trade || type.payout) {
            Entry(fields.amount, { fields = fields.copy(amount = it.take(24)) },
                if (type.trade) "Сумма сделки, $symbol" else "Получено, $symbol", commands.busy, KeyboardType.Decimal)
        }
        if (type.trade) {
            Entry(fields.fee, { fields = fields.copy(fee = it.take(24)) }, "Комиссия, $symbol", commands.busy, KeyboardType.Decimal)
            if (bond) Entry(fields.accrued, { fields = fields.copy(accrued = it.take(24)) }, "НКД за сделку, $symbol", commands.busy, KeyboardType.Decimal)
        }
        if (type == PositionAction.Split) {
            Entry(fields.multiplier, { fields = fields.copy(multiplier = it.take(19)) }, "Коэффициент дробления", commands.busy, KeyboardType.Number)
        }
        if (type == PositionAction.Amortize) {
            Entry(fields.nominalBefore, { fields = fields.copy(nominalBefore = it.take(24)) }, "Прежний номинал за бумагу, $symbol", commands.busy, KeyboardType.Decimal)
            Entry(fields.nominalAfter, { fields = fields.copy(nominalAfter = it.take(24)) }, "Новый номинал за бумагу, $symbol", commands.busy, KeyboardType.Decimal)
        }
        if (existing != null) RemovalAction(remove, { remove = true }, commands.busy) { save(retained) }
    }
}

@Composable
internal fun InvestmentPriceForm(
    position: InvestmentPosition, existing: PositionPrice?, currency: MoneyCurrency,
    month: YearMonth, commands: BookCommands, close: () -> Unit, save: (List<PositionPrice>) -> Unit,
) {
    val bond = position.kind == SecurityKind.Bond
    val quote = existing as? PositionPrice.BondQuote
    var date by remember { mutableStateOf(existing?.date?.format(datePattern) ?: defaultDate(month)) }
    var price by remember { mutableStateOf((existing as? PositionPrice.PerUnit)?.minor?.let(::amountText).orEmpty()) }
    var percent by remember { mutableStateOf(quote?.percent?.toPlainString().orEmpty()) }
    var face by remember { mutableStateOf(quote?.nominal?.let(::amountText).orEmpty()) }
    var accrued by remember { mutableStateOf(quote?.accrued?.let(::amountText).orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var remove by remember { mutableStateOf(false) }
    val retained = remember(position.prices, existing) { position.prices.filterNot { it.date == existing?.date } }
    fun parse(day: LocalDate): PositionPrice {
        if (!bond) return PositionPrice.PerUnit(day, requireNotNull(parseMinor(price)) { "Введите цену за бумагу" })
        val plain = percent.trim().replace(',', '.')
        require(plain.matches(Regex("[0-9]+(?:\\.[0-9]{1,8})?"))) { "Введите процент от номинала" }
        val nominal = requireNotNull(parseMinor(face)) { "Введите непогашенный номинал" }
        val interest = if (accrued.isBlank()) 0L else requireNotNull(parseMinor(accrued)) { "Введите НКД за бумагу" }
        return PositionPrice.BondQuote(day, plain.toBigDecimal(), nominal, interest)
    }

    Editor("Ручная цена", commands, error, close, "Сохранить цену", submit = {
        try {
            val day = requireNotNull(dateValue(date)) { "Введите дату в формате ДД.ММ.ГГГГ" }
            require(retained.none { it.date == day }) { "Цена на эту дату уже есть. Откройте её для изменения" }
            save(retained + parse(day))
        } catch (problem: IllegalArgumentException) { error = problem.message ?: "Проверьте цену" }
    }) {
        DateEntry(date, { date = it; error = null }, "Дата цены", commands.busy)
        val symbol = currency.symbol
        if (bond) {
            Entry(percent, { percent = it.take(23); error = null }, "Цена, % от номинала", commands.busy, KeyboardType.Decimal)
            Entry(face, { face = it.take(24); error = null }, "Непогашенный номинал, $symbol", commands.busy, KeyboardType.Decimal)
            Entry(accrued, { accrued = it.take(24); error = null }, "НКД за бумагу, $symbol", commands.busy, KeyboardType.Decimal)
        } else Entry(price, { price = it.take(24); error = null }, "Цена за бумагу, $symbol", commands.busy, KeyboardType.Decimal)
        if (existing != null) RemovalAction(remove, { remove = true }, commands.busy) { save(retained) }
    }
}

@Composable
private fun RemovalAction(confirm: Boolean, prepare: () -> Unit, busy: Boolean, remove: () -> Unit) {
    if (confirm) {
        Text("Запись останется в истории позиции.")
        TextButton(remove, enabled = !busy) { Text("Подтвердить удаление из текущей версии") }
    } else {
        TextButton(prepare, enabled = !busy) { Text("Убрать из текущей версии") }
    }
}
