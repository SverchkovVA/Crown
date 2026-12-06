package ru.crown.finance.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import ru.crown.finance.ledger.AccountBalance
import ru.crown.finance.ledger.Allocation
import ru.crown.finance.ledger.ReconciliationPreview
import ru.crown.finance.ledger.ImportChoice
import ru.crown.finance.ledger.AccountKind
import ru.crown.finance.ledger.MoneyCurrency
import ru.crown.finance.ledger.ImageMode
import ru.crown.finance.ledger.InvestmentPosition
import ru.crown.finance.ledger.InvestmentVersion
import ru.crown.finance.ledger.Bank
import ru.crown.finance.ledger.TagEvent
import ru.crown.finance.ledger.FilterEvent
import ru.crown.finance.ledger.JournalQuery
import ru.crown.finance.ledger.CategoryRule
import ru.crown.finance.ledger.CategoryRuleEvent
import ru.crown.finance.ledger.suggestCategory
import ru.crown.finance.ledger.Category
import ru.crown.finance.ledger.categoryKinds
import ru.crown.finance.ledger.Operation
import ru.crown.finance.ledger.JournalExport
import ru.crown.finance.ledger.JournalFormat
import ru.crown.finance.ledger.OperationKind
import ru.crown.finance.ledger.parseMinor
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.UUID

internal data class BookSyncActions(
    val prepare: suspend (String) -> ru.crown.finance.ledger.BookSyncSnapshot,
    val receive: suspend (String, ByteArray) -> String,
    val retry: suspend (String) -> String,
    val review: suspend (String) -> List<ru.crown.finance.ledger.PendingSyncEntry>,
    val choose: suspend (String, String, String, Boolean) -> String,
)

internal data class BookCommands(
    val busy: Boolean,
    val error: String?,
    val clearError: () -> Unit,
    val changeMonth: (Int) -> Unit,
    val addAccount: (String, Long, LocalDate, String?, AccountKind, MoneyCurrency, () -> Unit) -> Unit,
    val addOperation: (Operation, () -> Unit) -> Unit,
    val reviseOperation: (Operation, Operation?, () -> Unit) -> Unit,
    val backup: (CharArray) -> Unit,
    val export: (JournalExport, JournalFormat) -> Unit,
    val addCategory: (String, OperationKind, String?, () -> Unit) -> Unit,
    val inspectBackup: () -> Unit,
    val setPeriodClosed: (YearMonth, Boolean, String) -> Unit,
    val reconcile: (ReconciliationPreview, Long, () -> Unit) -> Unit,
    val chooseStatement: () -> Unit,
    val importStatement: (String, List<ImportChoice>) -> Unit,
    val addBank: (String, () -> Unit) -> Unit,
    val saveTag: (String, TagEvent?, Boolean, () -> Unit) -> Unit,
    val assignTags: (String, Set<String>, Set<String>, () -> Unit) -> Unit,
    val saveFilter: (String, JournalQuery, FilterEvent?, Boolean, () -> Unit) -> Unit,
    val saveRule: (CategoryRule, CategoryRuleEvent?, () -> Unit) -> Unit,
    val saveBonusProgram: (String, ru.crown.finance.ledger.BonusProgramEvent?, Boolean, () -> Unit) -> Unit,
    val saveBonusEntry: (ru.crown.finance.ledger.BonusEntryEvent, ru.crown.finance.ledger.BonusEntryEvent?, () -> Unit) -> Unit,
    val changePassword: (CharArray, CharArray, () -> Unit) -> Unit,
    val saveDeposit: (String, String, ru.crown.finance.ledger.DepositScenario, ru.crown.finance.ledger.DepositEvent?, Boolean, () -> Unit) -> Unit,
    val savePlan: (String, String, ru.crown.finance.ledger.PlanningConditions, ru.crown.finance.ledger.PlanningEvent?, Boolean, () -> Unit) -> Unit,
    val saveCatalog: (ru.crown.finance.ledger.CatalogVersion, ru.crown.finance.ledger.CatalogValue, () -> Unit) -> Unit,
    val saveCalendarMatch: (ru.crown.finance.ledger.PlanningEvent, ru.crown.finance.ledger.CalendarPaymentKey, ru.crown.finance.ledger.CalendarMatchEvent?, Operation?, () -> Unit) -> Unit,
    val paymentAlerts: Boolean = false,
    val setPaymentAlerts: ((Boolean) -> Unit)? = null,
    val pairComputer: (() -> Unit)? = null,
    val inspectTransfer: (() -> Unit)? = null,
    val transferPreflight: String? = null,
    val pairingBookId: String? = null,
    val copyForWindows: (suspend (String) -> Pair<String, ByteArray>)? = null,
    val syncActions: BookSyncActions? = null,
    val selectCurrency: ((MoneyCurrency) -> Unit)? = null,
    val chooseImage: ((ImageMode) -> Unit)? = null,
    val saveInvestment: ((String, InvestmentPosition, InvestmentVersion?, Boolean, () -> Unit) -> Unit)? = null,
)

internal val datePattern = DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT)

internal fun dateValue(text: String): LocalDate? =
    runCatching { LocalDate.parse(text.trim(), datePattern) }.getOrNull()?.takeIf { it.year in 1900..9999 }

@Composable
internal fun AccountEditor(
    month: YearMonth, banks: List<Bank>, commands: BookCommands, close: () -> Unit,
    initialCurrency: MoneyCurrency = MoneyCurrency.RUB,
) {
    var bank by remember { mutableStateOf<String?>(null) }
    var kind by remember { mutableStateOf(AccountKind.Other) }
    var currency by remember { mutableStateOf(initialCurrency) }
    var name by remember { mutableStateOf("") }
    var opening by remember { mutableStateOf("") }
    var date by remember { mutableStateOf(defaultDate(month)) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(name, opening, date, bank, kind, currency) {
        error = null
        commands.clearError()
    }
    Editor(
        "Новый счёт", commands, error, close, "Сохранить счёт",
        submit = {
            val amount = if (opening.isBlank()) 0L else parseMinor(opening, signed = true)
            val day = dateValue(date)
            error = when {
                name.isBlank() -> "Введите название счёта"
                amount == null -> "Проверьте начальный остаток"
                day == null -> "Введите дату в формате ДД.ММ.ГГГГ"
                else -> null
            }
            if (error == null && amount != null && day != null) {
                commands.addAccount(name, amount, day, bank, kind, currency, close)
            }
        },
    ) {
        Entry(name, { name = it.take(100) }, "Название счёта", commands.busy)
        Choice("Вид счёта", kind, AccountKind.entries, AccountKind::title, !commands.busy) { kind = it }
        Choice("Валюта", currency, MoneyCurrency.entries, { "${it.name} · ${it.title}" }, !commands.busy) { currency = it }
        if (banks.isNotEmpty()) {
            Choice("Банк", bank, listOf(null) + banks.map(Bank::id), { id ->
                banks.firstOrNull { it.id == id }?.name ?: "Без банка"
            }, !commands.busy) { bank = it }
        }
        Entry(opening, { opening = it.take(24) }, "Начальный остаток, ${currency.symbol}", commands.busy, KeyboardType.Decimal)
        DateEntry(date, { date = it }, "Дата остатка · ДД.ММ.ГГГГ", commands.busy)
    }
}

@Composable
internal fun OperationEditor(
    accounts: List<AccountBalance>,
    categories: List<Category>,
    month: YearMonth,
    preferredAccount: String?,
    commands: BookCommands,
    close: () -> Unit,
    existing: Operation? = null,
    rules: List<CategoryRule> = emptyList(),
) {
    val currency = accounts.first().account.currency
    val kinds = remember(accounts.size) {
        if (accounts.size >= 2) listOf(OperationKind.Expense, OperationKind.Income, OperationKind.Transfer)
        else listOf(OperationKind.Expense, OperationKind.Income)
    }
    var kind by remember { mutableStateOf(existing?.kind ?: OperationKind.Expense) }
    var origin by remember { mutableStateOf(existing?.accountId ?: preferredAccount?.takeIf { id -> accounts.any { it.account.id == id } } ?: accounts.first().account.id) }
    var destination by remember { mutableStateOf(existing?.destinationId) }
    var amount by remember { mutableStateOf(existing?.let { amountText(it.amountMinor) }.orEmpty()) }
    var fee by remember { mutableStateOf(existing?.feeMinor?.takeIf { it > 0 }?.let(::amountText).orEmpty()) }
    var feeCategory by remember { mutableStateOf(existing?.feeCategoryId) }
    var category by remember { mutableStateOf(existing?.categoryId) }
    var split by remember { mutableStateOf(existing?.parts?.isNotEmpty() == true) }
    var allocations by remember {
        mutableStateOf(existing?.parts?.map { DraftAllocation(it.categoryId, amountText(it.amountMinor)) }
            ?.takeIf { it.isNotEmpty() } ?: listOf(DraftAllocation(null, ""), DraftAllocation(null, "")))
    }
    var date by remember { mutableStateOf(existing?.date?.format(datePattern) ?: defaultDate(month)) }
    var description by remember { mutableStateOf(existing?.description.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    val transfer = kind == OperationKind.Transfer
    val availableCategories = categories.filter { it.kind == kind }
    LaunchedEffect(kind, origin, destination, amount, fee, feeCategory, category, date, description, allocations, split) {
        error = null
        commands.clearError()
    }
    Editor(
        if (existing == null) "Новая операция" else "Исправление операции",
        commands, error, close, "Сохранить операцию",
        submit = {
            val minor = parseMinor(amount)
            val commission = if (!transfer || fee.isBlank()) 0L else parseMinor(fee)
            val day = dateValue(date)
            val partValues = if (split) allocations.map { parseMinor(it.amount) } else emptyList()
            val partTotal = partValues.filterNotNull().fold(java.math.BigInteger.ZERO) { sum, value -> sum + value.toBigInteger() }
            error = when {
                minor == null || minor <= 0 -> "Введите положительную сумму"
                commission == null -> "Проверьте сумму комиссии"
                transfer && commission > Long.MAX_VALUE - minor -> "Сумма с комиссией слишком велика"
                split && partValues.any { it == null || it <= 0L } -> "Введите положительные суммы частей"
                split && allocations.map { it.categoryId }.distinct().size != allocations.size -> "Объедините части одной категории"
                split && partTotal != minor.toBigInteger() -> "Сумма частей должна равняться сумме операции"
                day == null -> "Введите дату в формате ДД.ММ.ГГГГ"
                transfer && destination == null -> "Выберите счёт зачисления"
                else -> null
            }
            if (error == null && minor != null && commission != null && day != null) {
                val operation = Operation(
                    existing?.id ?: UUID.randomUUID().toString(), kind, day, origin,
                    minor, description.trim().ifBlank { kind.label() },
                    destination.takeIf { transfer }, commission, category.takeUnless { split },
                    if (split) allocations.mapIndexed { index, row -> Allocation(row.categoryId, requireNotNull(partValues[index])) } else emptyList(),
                    feeCategoryId = feeCategory.takeIf { transfer && commission > 0 },
                )
                if (existing == null) {
                    commands.addOperation(operation, close)
                } else {
                    commands.reviseOperation(existing, operation, close)
                }
            }
        },
    ) {
        Choice("Вид операции", kind, kinds, OperationKind::label, !commands.busy) {
            if (kind != it) {
                category = null
                split = false
                allocations = listOf(DraftAllocation(null, ""), DraftAllocation(null, ""))
            }
            kind = it
        }
        Choice(
            if (transfer) "Со счёта" else "Счёт", origin,
            accounts.map { it.account.id }, { id -> accounts.first { it.account.id == id }.account.name },
            !commands.busy,
        ) {
            origin = it
            if (destination == it) destination = null
        }
        if (transfer) {
            Choice(
                "На счёт", destination, accounts.map { it.account.id }.filter { it != origin },
                { id -> accounts.first { it.account.id == id }.account.name }, !commands.busy,
            ) { destination = it }
        }
        Entry(amount, { amount = it.take(24) }, "Сумма, ${currency.symbol}", commands.busy, KeyboardType.Decimal)
        if (transfer) {
            Entry(fee, { fee = it.take(24) }, "Комиссия, ${currency.symbol}", commands.busy, KeyboardType.Decimal)
            if ((parseMinor(fee) ?: 0L) > 0L) {
                val fees = categories.filter { it.kind == OperationKind.Expense }.associate { it.id to it.name }
                Choice("Категория комиссии", feeCategory, listOf(null) + fees.keys,
                    { fees[it] ?: "Без категории" }, !commands.busy) { feeCategory = it }
                if (feeCategory == null) Text("Для обмена с Windows выберите расходную категорию комиссии.")
            }
        }
        DateEntry(date, { date = it }, "Дата · ДД.ММ.ГГГГ", commands.busy)
        Entry(description, { description = it.take(200) }, "Описание", commands.busy)
        if (!transfer) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Разделить по категориям", Modifier.weight(1f))
                Switch(
                    checked = split, onCheckedChange = { split = it }, enabled = !commands.busy,
                    modifier = Modifier.semantics { contentDescription = "Разделить по категориям" },
                )
            }
        }
        if (!split && rules.isNotEmpty()) {
            val suggestion = suggestCategory(kind, origin, description, rules, categories, category)
            CategoryRuleHint(suggestion, rules, categories, !commands.busy) { category = it }
        }
        if (split) {
            AllocationFields(allocations, availableCategories, commands.busy, currency) { allocations = it }
        } else if (availableCategories.isNotEmpty()) {
            val names = availableCategories.associate { it.id to it.name }
            Choice("Категория", category, listOf(null) + names.keys, { names[it] ?: "Без категории" }, !commands.busy) {
                category = it
            }
        }
    }
}

@Composable
internal fun CategoryEditor(categories: List<Category>, commands: BookCommands, close: () -> Unit, selectable: (String) -> Boolean = { true }, showExisting: Boolean = true) {
    var name by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(OperationKind.Expense) }
    var parent by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(name, kind, parent) {
        error = null
        commands.clearError()
    }
    Editor(
        "Категории", commands, error, close, "Создать категорию",
        submit = {
            error = if (name.isBlank()) "Введите название категории" else null
            if (error == null) commands.addCategory(name, kind, parent) { name = "" }
        },
    ) {
        Entry(name, { name = it.take(80) }, "Название новой категории", commands.busy)
        Choice("Вид категории", kind, categoryKinds, OperationKind::label, !commands.busy) {
            if (kind != it) parent = null
            kind = it
        }
        val parents = categories.filter { it.kind == kind && selectable(it.id) }
        if (parents.isNotEmpty()) {
            Choice("Родительская категория", parent, listOf(null) + parents.map(Category::id), { id ->
                parents.firstOrNull { it.id == id }?.name ?: "Без родительской категории"
            }, !commands.busy) { parent = it }
        }
        if (showExisting && categories.isNotEmpty()) {
            for (type in categoryKinds) {
                val names = categories.filter { it.kind == type }
                if (names.isNotEmpty()) {
                    Text(type.label(), style = MaterialTheme.typography.titleMedium)
                    for (entry in names) Text(if (entry.parentId == null) entry.name else {
                        val parentName = categories.first { it.id == entry.parentId }.name
                        "$parentName / ${entry.name}"
                    })
                }
            }
        }
    }
}

internal val EditorReady = SemanticsPropertyKey<Boolean>("EditorReady")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Editor(
    title: String,
    commands: BookCommands,
    error: String?,
    close: () -> Unit,
    submitLabel: String,
    submit: () -> Unit,
    content: @Composable () -> Unit,
) {
    val focus = LocalFocusManager.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = { if (!commands.busy) close() },
        sheetState = sheet,
    ) {
        Column(
            Modifier.fillMaxWidth().imePadding().padding(start = 24.dp, end = 24.dp, bottom = 16.dp)
                .testTag("operation-editor")
                .semantics { this[EditorReady] = sheet.isVisible && !sheet.isAnimationRunning },
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WorkspaceTitle(title)
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) { content() }
            (error ?: commands.error)?.let { FormError(it) }
            if (commands.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Button({ focus.clearFocus(); submit() }, Modifier.fillMaxWidth(), enabled = !commands.busy) { Text(submitLabel) }
        }
    }
}

@Composable
internal fun <T> Choice(
    title: String,
    selected: T?,
    values: List<T>,
    describe: (T) -> String,
    enabled: Boolean,
    choose: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        val label = selected?.let(describe)
        OutlinedButton(
            { expanded = true }, Modifier.fillMaxWidth(), enabled = enabled,
        ) { Text(if (label == null) "Выбрать: ${title.lowercase()}" else "$title: $label") }
        DropdownMenu(expanded, { expanded = false }) {
            for (item in values) {
                DropdownMenuItem(text = { Text(describe(item)) }, onClick = {
                    expanded = false
                    choose(item)
                })
            }
        }
    }
}

internal fun amountText(minor: Long): String = BigDecimal.valueOf(minor, 2).toPlainString()

internal fun defaultDate(month: YearMonth): String {
    val today = LocalDate.now()
    return (if (month == YearMonth.from(today)) today else month.atEndOfMonth()).format(datePattern)
}
