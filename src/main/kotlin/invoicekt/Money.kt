package invoicekt

/** Money is always a Long count of minor units (cents, pence). No floating point anywhere. */
object Money {
    const val BPS_DENOMINATOR = 10_000L

    /**
     * Tax on one line: net * bps / 10_000, rounded half up. Rounding happens per line so the
     * invoice total is always the sum of printed line amounts.
     */
    fun taxOn(netMinor: Long, taxBps: Int): Long {
        require(netMinor >= 0) { "net must not be negative" }
        require(taxBps in 0..MAX_TAX_BPS) { "tax rate out of range: $taxBps" }
        val scaled = Math.multiplyExact(netMinor, taxBps.toLong())
        return (scaled + BPS_DENOMINATOR / 2) / BPS_DENOMINATOR
    }

    fun lineNet(quantity: Int, unitPriceMinor: Long): Long {
        require(quantity > 0) { "quantity must be positive" }
        require(unitPriceMinor >= 0) { "unit price must not be negative" }
        return Math.multiplyExact(quantity.toLong(), unitPriceMinor)
    }

    const val MAX_TAX_BPS = 10_000
}

data class LineAmounts(val netMinor: Long, val taxMinor: Long) {
    val grossMinor: Long get() = netMinor + taxMinor
}

data class Totals(val subtotalMinor: Long, val taxMinor: Long) {
    val totalMinor: Long get() = subtotalMinor + taxMinor
}

fun amountsFor(quantity: Int, unitPriceMinor: Long, taxBps: Int): LineAmounts {
    val net = Money.lineNet(quantity, unitPriceMinor)
    return LineAmounts(net, Money.taxOn(net, taxBps))
}

fun totalsOf(lines: List<LineAmounts>): Totals =
    Totals(lines.sumOf { it.netMinor }, lines.sumOf { it.taxMinor })
