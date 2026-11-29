package ru.crown.finance.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.crown.finance.ledger.*
import java.time.LocalDate
import java.util.UUID

private sealed interface PositionForm {
    data class Identity(val saved: InvestmentVersion?) : PositionForm
    data class Event(val saved: InvestmentVersion, val event: PositionEvent?) : PositionForm
    data class Price(val saved: InvestmentVersion, val price: PositionPrice?) : PositionForm
    data object ReportDate : PositionForm
}

@Composable
internal fun InvestmentsPage(snapshot: LedgerSnapshot, commands: BookCommands, back: () -> Unit) {
    val save = commands.saveInvestment ?: return
    val versions = snapshot.investmentVersions
    val current = remember(versions) { currentInvestmentVersions(versions).toList().asReversed() }
    val brokers = snapshot.balances.map { it.account }.filter { it.kind == AccountKind.Brokerage }
    val openBrokers = brokers.filterNot { snapshot.catalogArchived(CatalogType.Account, it.id) }
    val currency = snapshot.currency
    var archived by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf<String?>(null) }
    var history by remember { mutableStateOf(false) }
    var historic by remember { mutableStateOf<InvestmentVersion?>(null) }
    var form by remember { mutableStateOf<PositionForm?>(null) }
    var reportDate by remember(snapshot.month) { mutableStateOf(snapshot.month.atEndOfMonth()) }
    val active = current.firstOrNull { it.positionId == selection }
    val chosen = historic ?: active
    val position = remember(chosen) { chosen?.position() }
    fun leaveDetail() {
        if (historic != null) historic = null
        else if (history) history = false
        else if (selection != null) selection = null
        else back()
    }
    fun openForm(value: PositionForm) {
        commands.clearError()
        form = value
    }
    fun closeForm() { form = null }

    BackHandler(enabled = form == null && !commands.busy) { leaveDetail() }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            TextButton(::leaveDetail, enabled = !commands.busy) { Text("← Назад") }
            WorkspaceTitle(position?.name ?: "Инвестиции")
            commands.error?.let { FormError(it) }
        }
        if (position == null) {
            item {
                if (openBrokers.isEmpty()) {
                    Text("Добавьте действующий брокерский счёт в разделе «Счета».")
                } else {
                    Button({ openForm(PositionForm.Identity(null)) }, Modifier.fillMaxWidth(), enabled = !commands.busy) {
                        Text("Новая позиция")
                    }
                }
                if (current.any { it.archived }) {
                    FilterChip(archived, { archived = !archived }, label = { Text("Показывать архив") })
                }
                if (current.none { archived || !it.archived } && openBrokers.isNotEmpty()) Text("Позиций пока нет")
            }
            items(current.filter { archived || !it.archived }, key = InvestmentVersion::positionId) { version ->
                val value = remember(version) { version.position() }
                OutlinedButton({
                    commands.clearError()
                    selection = version.positionId
                    history = false
                }, Modifier.fillMaxWidth(), enabled = !commands.busy) {
                    Text("${value.code} · ${value.name}" + if (version.archived) " · архив" else "")
                }
            }
        } else if (history && historic == null) {
            item { Text("Версии позиции", style = MaterialTheme.typography.titleLarge) }
            items(versions.filter { it.positionId == selection }.asReversed(), key = InvestmentVersion::sequence) { version ->
                val title = if (version == active) "Текущая версия" else "Версия ${version.sequence}"
                OutlinedButton({ historic = version }, Modifier.fillMaxWidth()) { Text(title) }
            }
        } else if (chosen != null) {
            item {
                Text("${position.code} · ${position.kind.title} · ${currency.name}")
                brokers.firstOrNull { it.id == position.accountId }?.let { Text(it.name) }
                if (chosen.archived) Text("В архиве")
                if (historic != null) Text("Просмотр версии ${chosen.sequence}")
                TextButton({ openForm(PositionForm.ReportDate) }, enabled = !commands.busy) {
                    Text("Дата среза · ${reportDate.format(datePattern)}")
                }
                val report by produceState<PositionReport?>(null, chosen, reportDate) {
                    value = null
                    value = withContext(Dispatchers.Default) {
                        projectPosition(position.kind, position.events, position.prices, reportDate)
                    }
                }
                if (report == null) Text("Расчёт позиции…") else PositionSummary(requireNotNull(report), currency)
                if (historic == null && active != null) {
                    if (!active.archived) {
                        Button({ openForm(PositionForm.Event(active, null)) }, Modifier.fillMaxWidth(), enabled = !commands.busy) {
                            Text("Добавить событие")
                        }
                        OutlinedButton({ openForm(PositionForm.Price(active, null)) }, Modifier.fillMaxWidth(), enabled = !commands.busy) {
                            Text("Добавить цену")
                        }
                        TextButton({ openForm(PositionForm.Identity(active)) }, enabled = !commands.busy) {
                            Text("Изменить карточку")
                        }
                    }
                    TextButton({ history = true }, enabled = !commands.busy) { Text("История позиции") }
                    TextButton({
                        save(active.positionId, position, active, !active.archived) {}
                    }, enabled = !commands.busy) { Text(if (active.archived) "Вернуть из архива" else "В архив") }
                }
            }
            if (position.events.isNotEmpty()) item { Text("События", style = MaterialTheme.typography.titleLarge) }
            items(position.events.sortedWith(compareByDescending<PositionEvent> { it.date }.thenByDescending { it.sequence }), key = { "event-${it.id}" }) { event ->
                val label = "${event.date.format(datePattern)} · ${event.caption(currency)}"
                if (historic == null && !chosen.archived) {
                    OutlinedButton({ openForm(PositionForm.Event(chosen, event)) }, Modifier.fillMaxWidth(), enabled = !commands.busy) { Text(label) }
                } else Text(label)
            }
            if (position.prices.isNotEmpty()) item { Text("Ручные цены", style = MaterialTheme.typography.titleLarge) }
            items(position.prices.sortedByDescending(PositionPrice::date), key = { "price-${it.date}" }) { price ->
                val label = "${price.date.format(datePattern)} · ${price.caption(currency)}"
                if (historic == null && !chosen.archived) {
                    OutlinedButton({ openForm(PositionForm.Price(chosen, price)) }, Modifier.fillMaxWidth(), enabled = !commands.busy) { Text(label) }
                } else Text(label)
            }
        }
    }
    when (val edit = form) {
        is PositionForm.Identity -> InvestmentIdentityForm(edit.saved, if (edit.saved == null) openBrokers else brokers, commands, ::closeForm) { value ->
            val id = edit.saved?.positionId ?: UUID.randomUUID().toString()
            save(id, value, edit.saved, false) {
                selection = id
                closeForm()
            }
        }
        is PositionForm.Event -> {
            val value = remember(edit.saved) { edit.saved.position() }
            InvestmentEventForm(value, edit.event, currency, snapshot.month, commands, ::closeForm) { events ->
                save(edit.saved.positionId, value.copy(events = events), edit.saved, false, ::closeForm)
            }
        }
        is PositionForm.Price -> {
            val value = remember(edit.saved) { edit.saved.position() }
            InvestmentPriceForm(value, edit.price, currency, snapshot.month, commands, ::closeForm) { prices ->
                save(edit.saved.positionId, value.copy(prices = prices), edit.saved, false, ::closeForm)
            }
        }
        PositionForm.ReportDate -> ReportDateForm(reportDate, commands, ::closeForm) {
            reportDate = it
            closeForm()
        }
        null -> Unit
    }
}

@Composable
private fun ReportDateForm(day: LocalDate, commands: BookCommands, close: () -> Unit, applyDate: (LocalDate) -> Unit) {
    var date by remember { mutableStateOf(day.format(datePattern)) }
    var error by remember { mutableStateOf<String?>(null) }
    Editor("Дата инвестиционного отчёта", commands, error, close, "Показать отчёт", submit = {
        val selected = dateValue(date)
        if (selected != null) applyDate(selected) else error = "Введите дату в формате ДД.ММ.ГГГГ"
    }) {
        DateEntry(date, { date = it; error = null }, "Дата среза", commands.busy)
    }
}

@Composable
private fun PositionSummary(report: PositionReport, currency: MoneyCurrency) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Бумаг · ${report.quantity}", style = MaterialTheme.typography.titleMedium)
        Text("Стоимость открытых партий · ${money(report.cost, currency = currency)}")
        Text("Результат продаж и погашений · ${money(report.realized, signed = true, currency = currency)}")
        Text("Выплаты · ${money(report.distributions, currency = currency)}")
        val valuation = report.valuation
        if (valuation == null) {
            Text("Для оценки нужна цена на дату среза")
        } else {
            Text("Оценка · ${money(valuation.marketMinor, currency = currency)}")
            Text("Цена от ${valuation.price.date.format(datePattern)}", style = MaterialTheme.typography.bodySmall)
        }
        if (report.sales.isNotEmpty()) {
            HorizontalDivider()
            Text("Списания FIFO")
            val shown = report.sales.takeLast(5)
            for (sale in shown.reversed()) {
                Text("${sale.event.date.format(datePattern)} · ${sale.event.quantity} шт. · себестоимость ${money(sale.cost, currency = currency)}")
            }
            if (report.sales.size > shown.size) Text("Показано последних списаний: ${shown.size} из ${report.sales.size}")
        }
    }
}

private fun PositionEvent.caption(currency: MoneyCurrency) = when (this) {
    is PositionEvent.Trade -> "${kind.title} · $quantity шт. · ${money(amount, currency = currency)}"
    is PositionEvent.Distribution -> "${if (coupon) "Купон" else "Дивиденды"} · ${money(received, currency = currency)}"
    is PositionEvent.Split -> "Дробление · ×$multiplier"
    is PositionEvent.Amortization -> "Частичное погашение · $quantity шт."
}

private fun PositionPrice.caption(currency: MoneyCurrency) = when (this) {
    is PositionPrice.PerUnit -> money(minor, currency = currency)
    is PositionPrice.BondQuote -> "${percent.toPlainString().replace('.', ',')} % · НКД ${money(accrued, currency = currency)}"
}
