package invoicekt

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class MoneyTest {
    @Test
    fun `zero rate gives zero tax`() = assertEquals(0, Money.taxOn(12_345, 0))

    @Test
    fun `twenty percent of 100 00 is 20 00`() = assertEquals(2_000, Money.taxOn(10_000, 2_000))

    @Test
    fun `half a minor unit rounds up`() {
        // 5% of 10 minor units is 0.5
        assertEquals(1, Money.taxOn(10, 500))
    }

    @Test
    fun `just under half rounds down`() {
        // 4.99% of 10 minor units is 0.499
        assertEquals(0, Money.taxOn(10, 499))
    }

    @Test
    fun `fractional basis points are not lost on large amounts`() {
        // 8.25% of 1_000_001 = 82_500.0825
        assertEquals(82_500, Money.taxOn(1_000_001, 825))
    }

    @Test
    fun `a hundred percent rate doubles the net`() {
        val a = amountsFor(3, 333, 10_000)
        assertEquals(999, a.netMinor)
        assertEquals(999, a.taxMinor)
        assertEquals(1_998, a.grossMinor)
    }

    @Test
    fun `negative net is rejected`() {
        assertFailsWith<IllegalArgumentException> { Money.taxOn(-1, 100) }
    }

    @Test
    fun `rate above one hundred percent is rejected`() {
        assertFailsWith<IllegalArgumentException> { Money.taxOn(100, 10_001) }
    }

    @Test
    fun `quantity must be positive`() {
        assertFailsWith<IllegalArgumentException> { Money.lineNet(0, 100) }
    }

    @Test
    fun `overflow is reported instead of wrapping`() {
        assertFailsWith<ArithmeticException> { Money.lineNet(Int.MAX_VALUE, Long.MAX_VALUE) }
    }

    @Test
    fun `totals are the sum of per line amounts, rounded per line`() {
        // three lines of 3 minor units at 5%: each line tax is 0.15 -> 0, so the invoice tax is 0
        val lines = List(3) { amountsFor(1, 3, 500) }
        val t = totalsOf(lines)
        assertEquals(9, t.subtotalMinor)
        assertEquals(0, t.taxMinor)
        assertEquals(9, t.totalMinor)
    }

    @Test
    fun `mixed rates add up`() {
        val t = totalsOf(listOf(amountsFor(2, 1_050, 2_000), amountsFor(1, 4_999, 700)))
        assertEquals(2_100 + 4_999, t.subtotalMinor)
        assertEquals(420 + 350, t.taxMinor)
        assertEquals(7_869, t.totalMinor)
    }
}
