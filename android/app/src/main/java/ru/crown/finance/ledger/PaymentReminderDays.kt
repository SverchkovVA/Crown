package ru.crown.finance.ledger

import java.time.LocalDate

internal const val REMINDER_DAYS = 14L

/** Даты ближайших неподтверждённых расходов. Отчёт и журнал не меняются. */
internal fun paymentReminderDays(snapshot: LedgerSnapshot, today: LocalDate): Set<LocalDate> {
    val last = minOf(today.plusDays(REMINDER_DAYS - 1), LocalDate.of(9999, 12, 31))
    val operations = snapshot.currentOperations().associateBy(Operation::id)
    val matches = currentCalendarMatches(snapshot.calendarMatchEvents)
        .filterNot(CalendarMatchEvent::cancelled)
        .groupBy { it.key.calendarId to it.key.conditionsHash }
    val days = mutableSetOf<LocalDate>()
    for (event in currentPlans(snapshot.planningEvents)) {
        if (event.archived || event.kind != PlanningKind.Calendar.wire) continue
        val plan = event.conditions() as CalendarPlan
        val bySchedule = matches[event.id to event.conditionsHash()].orEmpty()
            .groupBy { it.key.scheduleIndex to it.key.date }
        for ((index, schedule) in plan.schedules.withIndex()) {
            if (schedule.income) continue
            // Одно расписание за раз сохраняет лимит прогноза даже в крупном календаре.
            for (payment in forecastPayments(CalendarPlan(listOf(schedule)), today, last)) {
                if (payment.date in days) continue
                val matched = bySchedule[index to payment.date.toString()].orEmpty().any { link ->
                    val operation = operations[link.operationId]
                    operation != null && operation.fingerprint() == link.operationVersion &&
                        operation.matchesPayment(link.key.accountId, payment)
                }
                if (!matched) days += payment.date
            }
            if (days.size.toLong() == last.toEpochDay() - today.toEpochDay() + 1) return days
        }
    }
    return days
}
