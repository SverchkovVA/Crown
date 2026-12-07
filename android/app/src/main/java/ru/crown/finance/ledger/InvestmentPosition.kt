package ru.crown.finance.ledger

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.time.LocalDate

internal enum class SecurityKind(val title: String) { Stock("Акция"), Bond("Облигация"), Fund("БПИФ") }
internal enum class TradeKind(val title: String) { Buy("Покупка"), Sell("Продажа"), Redeem("Погашение") }

internal sealed interface PositionEvent {
    val id: String
    val date: LocalDate
    val sequence: Long

    data class Trade(
        override val id: String,
        override val date: LocalDate,
        override val sequence: Long,
        val kind: TradeKind,
        val quantity: Long,
        val amount: Long,
        val fee: Long = 0,
        val accruedInterest: Long? = null,
    ) : PositionEvent {
        fun cash(): BigInteger {
            val settlement = amount.toBigInteger() + (accruedInterest ?: 0).toBigInteger()
            return (if (kind == TradeKind.Buy) -settlement else settlement) - fee.toBigInteger()
        }
    }

    data class Distribution(
        override val id: String,
        override val date: LocalDate,
        override val sequence: Long,
        val received: Long,
        val coupon: Boolean,
    ) : PositionEvent

    data class Split(
        override val id: String,
        override val date: LocalDate,
        override val sequence: Long,
        val multiplier: Long,
    ) : PositionEvent

    data class Amortization(
        override val id: String,
        override val date: LocalDate,
        override val sequence: Long,
        val quantity: Long,
        val nominalBefore: Long,
        val nominalAfter: Long,
    ) : PositionEvent
}

internal sealed interface PositionPrice {
    val date: LocalDate

    data class PerUnit(override val date: LocalDate, val minor: Long) : PositionPrice
    data class BondQuote(
        override val date: LocalDate, val percent: BigDecimal, val nominal: Long, val accrued: Long,
    ) : PositionPrice
}

internal data class OpenSecurityLot(val acquisitionId: String, val date: LocalDate, val shares: Long, val cost: BigInteger)
internal data class DisposedShares(val acquisitionId: String, val shares: Long, val cost: BigInteger)

internal data class SecurityDisposal(val event: PositionEvent.Trade, val allocations: List<DisposedShares>) {
    val cost get() = allocations.fold(BigInteger.ZERO) { total, part -> total + part.cost }
    val realized get() = event.cash() - cost
}

internal data class PositionValuation(val price: PositionPrice, val marketMinor: BigInteger)
internal data class PositionReport(
    val lots: List<OpenSecurityLot>,
    val sales: List<SecurityDisposal>,
    val realized: BigInteger,
    val distributions: BigInteger,
    val purchases: BigInteger,
    val valuation: PositionValuation?,
) {
    val quantity: Long get() = lots.fold(0L) { count, lot -> Math.addExact(count, lot.shares) }
    val cost: BigInteger get() = lots.fold(BigInteger.ZERO) { total, lot -> total + lot.cost }
}

private fun proportionalCost(total: BigInteger, part: Long, whole: Long): BigInteger {
    val denominator = whole.toBigInteger()
    val (amount, remainder) = (total * part.toBigInteger()).divideAndRemainder(denominator)
    return if (remainder.shiftLeft(1) >= denominator) amount + BigInteger.ONE else amount
}

private class FifoLot(private val acquisition: PositionEvent.Trade) {
    private var quantity = acquisition.quantity
    private var cost = -acquisition.cash()
    private var accrued = (acquisition.accruedInterest ?: 0).toBigInteger()
    private var sold = 0L
    val available get() = quantity - sold

    private fun allocated(value: BigInteger, amount: Long) = proportionalCost(value, amount, quantity)

    fun dispose(shares: Long): DisposedShares {
        val before = allocated(cost, sold)
        sold += shares
        return DisposedShares(acquisition.id, shares, allocated(cost, sold) - before)
    }

    fun state() = OpenSecurityLot(acquisition.id, acquisition.date, available, cost - allocated(cost, sold))

    fun split(multiplier: Long) {
        val remaining = state()
        quantity = Math.multiplyExact(remaining.shares, multiplier)
        cost = remaining.cost
        sold = 0L
    }

    fun amortize(before: Long, after: Long): BigInteger {
        val remaining = state()
        accrued -= allocated(accrued, sold)
        val principalCost = proportionalCost(remaining.cost - accrued, before - after, before)
        quantity = remaining.shares
        cost = remaining.cost - principalCost
        sold = 0
        return principalCost
    }
}

private fun PositionEvent.validate(kind: SecurityKind) {
    require(id.length in 1..64 && date.year in 1900..9999 && sequence > 0) { "Проверьте дату и порядок события" }
    val bond = kind == SecurityKind.Bond
    when (this) {
        is PositionEvent.Trade -> {
            require(quantity > 0 && fee >= 0 && amount >= 0 && (amount > 0 || this.kind == TradeKind.Redeem)) {
                "Проверьте количество, сумму и комиссию сделки"
            }
            require((accruedInterest != null) == bond && (accruedInterest ?: 0) >= 0) { "Проверьте НКД сделки" }
            require(this.kind != TradeKind.Redeem || bond) { "Погашение предусмотрено для облигаций" }
            require(cash().bitLength() < 64 && cash() != Long.MIN_VALUE.toBigInteger()) { "Движение превышает допустимый размер" }
        }
        is PositionEvent.Distribution -> require(received > 0 && bond == coupon) {
            "Укажите купон для облигации или дивиденды для акции и фонда"
        }
        is PositionEvent.Split -> require(kind == SecurityKind.Stock && multiplier >= 2) { "Проверьте дробление акции" }
        is PositionEvent.Amortization -> require(bond && quantity > 0 && nominalAfter in 1 until nominalBefore) {
            "Проверьте сумму частичного погашения облигации"
        }
    }
}

private fun PositionPrice.perUnitMinor(kind: SecurityKind): BigDecimal {
    require(date.year in 1900..9999)
    return when (this) {
        is PositionPrice.PerUnit -> {
            require(kind != SecurityKind.Bond && minor > 0) { "Введите цену акции или фонда за бумагу" }
            minor.toBigDecimal()
        }
        is PositionPrice.BondQuote -> {
            require(kind == SecurityKind.Bond && nominal > 0 && accrued >= 0 &&
                percent.signum() > 0 && percent.precision() <= 18 && percent.scale() in 0..8
            ) { "Проверьте цену облигации, номинал и НКД" }
            percent.multiply(nominal.toBigDecimal()).movePointLeft(2).add(accrued.toBigDecimal())
        }
    }
}

internal fun projectPosition(
    kind: SecurityKind, events: List<PositionEvent>, prices: List<PositionPrice>, asOf: LocalDate,
): PositionReport {
    require(asOf.year in 1900..9999)
    require(events.size <= 10_000 && prices.size <= 10_000) { "Сократите список событий или цен" }
    require(events.map(PositionEvent::id).distinct().size == events.size &&
        events.map { it.date to it.sequence }.distinct().size == events.size
    ) { "События должны иметь уникальные позиции в порядке дня" }
    require(prices.map(PositionPrice::date).distinct().size == prices.size) { "Оставьте одну цену на каждую дату" }
    events.forEach { it.validate(kind) }
    prices.forEach { it.perUnitMinor(kind) }

    val lots = ArrayDeque<FifoLot>()
    val sales = mutableListOf<SecurityDisposal>()
    var quantity = 0L
    var realized = BigInteger.ZERO
    var distributions = BigInteger.ZERO
    var purchases = BigInteger.ZERO
    var nominal: Long? = null
    var lastSplit: LocalDate? = null
    for (event in events.sortedWith(compareBy(PositionEvent::date, PositionEvent::sequence))) {
        if (event.date > asOf) break
        when (event) {
            is PositionEvent.Trade -> if (event.kind == TradeKind.Buy) {
                quantity = Math.addExact(quantity, event.quantity)
                purchases -= event.cash()
                lots.addLast(FifoLot(event))
            } else {
                require(event.quantity <= quantity) { "На дату продажи или погашения недостаточно бумаг" }
                var left = event.quantity
                val parts = mutableListOf<DisposedShares>()
                while (left > 0) {
                    val lot = lots.first()
                    val take = minOf(left, lot.available)
                    parts += lot.dispose(take)
                    left -= take
                    if (lot.available == 0L) lots.removeFirst()
                }
                quantity -= event.quantity
                val sale = SecurityDisposal(event, parts)
                sales += sale
                realized += sale.realized
            }
            is PositionEvent.Distribution -> distributions += event.received.toBigInteger()
            is PositionEvent.Split -> {
                require(quantity > 0) { "Нет открытых акций для дробления" }
                quantity = Math.multiplyExact(quantity, event.multiplier)
                lots.forEach { it.split(event.multiplier) }
                lastSplit = event.date
            }
            is PositionEvent.Amortization -> {
                require(event.quantity == quantity && (nominal == null || nominal == event.nominalBefore)) {
                    "Количество и прежний номинал должны совпадать с открытой позицией"
                }
                val allocated = lots.fold(BigInteger.ZERO) { total, lot ->
                    total + lot.amortize(event.nominalBefore, event.nominalAfter)
                }
                val paid = (event.nominalBefore - event.nominalAfter).toBigInteger() * event.quantity.toBigInteger()
                require(paid.bitLength() < 64) { "Сумма погашения превышает допустимый размер" }
                realized += paid - allocated
                nominal = event.nominalAfter
            }
        }
    }
    val splitDate = lastSplit
    val price = prices.asSequence().filter { it.date <= asOf && (splitDate == null || it.date >= splitDate) }
        .maxByOrNull(PositionPrice::date)
        ?.takeIf { it !is PositionPrice.BondQuote || nominal == null || it.nominal == nominal }
    val valuation = price?.let {
        PositionValuation(it, it.perUnitMinor(kind).multiply(quantity.toBigDecimal())
            .setScale(0, RoundingMode.HALF_UP).toBigIntegerExact())
    }
    return PositionReport(lots.map(FifoLot::state), sales, realized, distributions, purchases, valuation)
}
