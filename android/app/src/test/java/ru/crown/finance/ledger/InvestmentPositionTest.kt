package ru.crown.finance.ledger

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class InvestmentPositionTest {
    private val day = LocalDate.of(2026, 11, 29)
    private fun trade(id: String, sequence: Long, kind: TradeKind, quantity: Long, amount: Long, fee: Long = 0, accrued: Long? = null) =
        PositionEvent.Trade(id, day, sequence, kind, quantity, amount, fee, accrued)

    @Test fun stockUsesSameFifoResultAsWindowsLedgerExample() {
        val events = listOf(
            trade("sale", 3, TradeKind.Sell, 4, 1600, 10),
            trade("first", 1, TradeKind.Buy, 3, 1000, 1),
            trade("second", 2, TradeKind.Buy, 2, 800, 2),
            PositionEvent.Distribution("dividend", day, 4, 123, coupon = false),
        )
        val report = projectPosition(SecurityKind.Stock, events, listOf(
            PositionPrice.PerUnit(day, 555), PositionPrice.PerUnit(day.plusDays(1), 999),
        ), day)
        assertEquals(1L, report.quantity)
        assertEquals(401.toBigInteger(), report.cost)
        assertEquals(188.toBigInteger(), report.realized)
        assertEquals(123.toBigInteger(), report.distributions)
        assertEquals(555.toBigInteger(), report.valuation?.marketMinor)
        assertEquals(listOf("first" to 1001.toBigInteger(), "second" to 401.toBigInteger()),
            report.sales.single().allocations.map { it.acquisitionId to it.cost })
    }

    @Test fun everyPartialSaleTogetherConsumesExactlyThePurchaseCost() {
        val purchase = trade("lot", 1, TradeKind.Buy, 9, 10, 1)
        val sales = List(9) { index -> trade("sale-$index", 2L + index, TradeKind.Sell, 1, 2) }
        val report = projectPosition(SecurityKind.Fund, listOf(purchase) + sales, emptyList(), day)
        assertEquals(0L, report.quantity)
        assertEquals(11.toBigInteger(), report.sales.fold(0.toBigInteger()) { sum, sale -> sum + sale.cost })
        assertEquals(7.toBigInteger(), report.realized)
    }

    @Test fun splitKeepsBasisAndInvalidatesPreSplitPrice() {
        val purchase = trade("buy", 1, TradeKind.Buy, 2, 3001)
        val split = PositionEvent.Split("split", day.plusDays(1), 1, 2)
        val report = projectPosition(SecurityKind.Stock, listOf(purchase, split),
            listOf(PositionPrice.PerUnit(day, 1700)), split.date)
        assertEquals(4L, report.quantity)
        assertEquals(3001.toBigInteger(), report.cost)
        assertNull(report.valuation)
    }

    @Test fun bondPreservesAccruedInterestWhenPrincipalIsAmortized() {
        val buy = trade("bond", 1, TradeKind.Buy, 2, 200000, fee = 100, accrued = 1000)
        val amortization = PositionEvent.Amortization("amortization", day, 2, 2, 100000, 90000)
        val coupon = PositionEvent.Distribution("coupon", day, 3, 1800, coupon = true)
        val quote = PositionPrice.BondQuote(day, BigDecimal("99.50"), 90000, 1000)
        val report = projectPosition(SecurityKind.Bond, listOf(buy, amortization, coupon), listOf(quote), day)
        assertEquals(2L, report.quantity)
        assertEquals(181090.toBigInteger(), report.cost)
        assertEquals((-10).toBigInteger(), report.realized)
        assertEquals(1800.toBigInteger(), report.distributions)
        assertEquals(181100.toBigInteger(), report.valuation?.marketMinor)
        assertNull(projectPosition(SecurityKind.Bond, listOf(buy, amortization), listOf(quote.copy(nominal = 100000)), day).valuation)
    }

    @Test fun oversellDuplicateOrderAndWrongBondFieldsAreRejected() {
        val purchase = trade("first", 1, TradeKind.Buy, 2, 100)
        val oversell = trade("sell", 2, TradeKind.Sell, 3, 100)
        assertThrows(IllegalArgumentException::class.java) {
            projectPosition(SecurityKind.Fund, listOf(purchase, oversell), emptyList(), day)
        }
        assertThrows(IllegalArgumentException::class.java) {
            projectPosition(SecurityKind.Stock, listOf(purchase, purchase.copy(id = "different")), emptyList(), day)
        }
        assertThrows(IllegalArgumentException::class.java) {
            projectPosition(SecurityKind.Bond, listOf(purchase), emptyList(), day)
        }
    }
}
