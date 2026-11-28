package invoicekt

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InvoiceRulesTest {
    private val line = NewLine("Consulting", 2, 5_000, 2_000)
    private val ok = NewInvoice("Acme Ltd", "ap@acme.example", "EUR", LocalDate.of(2026, 12, 31), listOf(line))

    @Test
    fun `a valid invoice has no problems`() = assertTrue(InvoiceRules.validate(ok).isEmpty())

    @Test
    fun `blank customer is reported`() =
        assertTrue(InvoiceRules.validate(ok.copy(customerName = "  ")).any { "customerName" in it })

    @Test
    fun `bad email is reported`() =
        assertTrue(InvoiceRules.validate(ok.copy(customerEmail = "nope")).any { "customerEmail" in it })

    @Test
    fun `lower case currency is reported`() =
        assertTrue(InvoiceRules.validate(ok.copy(currency = "eur")).any { "currency" in it })

    @Test
    fun `no lines is reported`() =
        assertTrue(InvoiceRules.validate(ok.copy(lines = emptyList())).any { "at least one line" in it })

    @Test
    fun `every bad line field is reported with its index`() {
        val bad = NewLine("", 0, -1, 10_001)
        val problems = InvoiceRules.validate(ok.copy(lines = listOf(line, bad)))
        assertEquals(4, problems.size)
        assertTrue(problems.all { it.startsWith("lines[1]") })
    }

    @Test
    fun `too many lines is reported`() {
        val many = List(InvoiceRules.MAX_LINES + 1) { line }
        assertTrue(InvoiceRules.validate(ok.copy(lines = many)).any { "at most" in it })
    }

    @Test
    fun `partial payment moves an issued invoice to partially paid`() =
        assertEquals(InvoiceStatus.PARTIALLY_PAID, InvoiceRules.statusAfterPayment(InvoiceStatus.ISSUED, 1_000, 400))

    @Test
    fun `paying the exact total settles the invoice`() =
        assertEquals(InvoiceStatus.PAID, InvoiceRules.statusAfterPayment(InvoiceStatus.PARTIALLY_PAID, 1_000, 1_000))

    @Test
    fun `an overdue invoice stays overdue until it is fully paid`() {
        assertEquals(InvoiceStatus.OVERDUE, InvoiceRules.statusAfterPayment(InvoiceStatus.OVERDUE, 1_000, 999))
        assertEquals(InvoiceStatus.PAID, InvoiceRules.statusAfterPayment(InvoiceStatus.OVERDUE, 1_000, 1_000))
    }

    @Test
    fun `payment on a draft is refused`() {
        assertFailsWith<IllegalArgumentException> { InvoiceRules.statusAfterPayment(InvoiceStatus.DRAFT, 1_000, 1) }
    }

    @Test
    fun `overdue only after the due date, not on it`() {
        val due = LocalDate.of(2026, 3, 10)
        assertFalse(InvoiceRules.isOverdue(InvoiceStatus.ISSUED, due, due))
        assertTrue(InvoiceRules.isOverdue(InvoiceStatus.ISSUED, due, due.plusDays(1)))
    }

    @Test
    fun `only issued and partially paid invoices can become overdue`() {
        val due = LocalDate.of(2026, 3, 10)
        val later = due.plusDays(30)
        val flags = InvoiceStatus.entries.associateWith { InvoiceRules.isOverdue(it, due, later) }
        assertEquals(setOf(InvoiceStatus.ISSUED, InvoiceStatus.PARTIALLY_PAID), flags.filterValues { it }.keys)
    }
}
