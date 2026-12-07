package ru.crown.finance.ledger

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class PaymentReminderDaysTest {
    private val today = LocalDate.of(2026, 11, 26)
    private val expense = PaymentSchedule("Расход", 10000, false, today)
    private val due = today.plusDays(2)
    private val operation = Operation("expense", OperationKind.Expense, today, "account", 10000, "Платёж")

    @Test fun datesExcludeIncomeArchivedAndOutsideWindow() {
        val current = plan("calendar", expense, expense.copy(first = due), expense.copy(first = due),
            expense.copy(first = today.plusDays(1), income = true), expense.copy(first = today.plusDays(14)))
        val old = plan("archive", expense.copy(first = today.plusDays(3))).copy(archived = true)
        assertEquals(setOf(today, due), paymentReminderDays(snapshot(operation, listOf(current, old)), today))
    }

    @Test fun exactMatchSuppressesAlertButChangedOperationOrCalendarRestoresIt() {
        val current = plan("calendar", expense)
        val payment = forecastPayments(current.conditions() as CalendarPlan, today, today).single()
        val link = CalendarMatchEvent(1, current.paymentKey("account", payment), 1, operation.id,
            operation.fingerprint(), false, null, 1)
        val original = snapshot(operation, listOf(current)).copy(calendarMatchEvents = listOf(link))
        assertEquals(emptySet<LocalDate>(), paymentReminderDays(original, today))
        assertEquals(emptySet<LocalDate>(), paymentReminderDays(original.copy(planningEvents = listOf(current.copy(name = "Новое название"))), today))
        assertEquals(setOf(today), paymentReminderDays(snapshot(operation.copy(description = "Исправление"), listOf(current)).copy(calendarMatchEvents = listOf(link)), today))
        assertEquals(setOf(today), paymentReminderDays(original.copy(planningEvents = listOf(plan("calendar", expense.copy(amount = 20000)))), today))
        assertEquals(setOf(today), paymentReminderDays(original.copy(calendarMatchEvents = listOf(link, link.copy(sequence = 2, cancelled = true, previousSequence = 1))), today))
    }

    private fun snapshot(entry: Operation, plans: List<PlanningEvent>) =
        LedgerSnapshot.from(YearMonth.from(today), listOf(Account("account", "Учебный счёт")), listOf(entry))
            .copy(planningEvents = plans)

    private fun plan(id: String, vararg schedules: PaymentSchedule) =
        PlanningEvent(1, id, PlanningKind.Calendar.wire, id, encodePlan(CalendarPlan(schedules.toList())), false, 1)
}
