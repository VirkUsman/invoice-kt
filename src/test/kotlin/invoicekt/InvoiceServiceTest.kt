package invoicekt

import kotlinx.coroutines.runBlocking
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InvoiceServiceTest : DbTest() {

    @Test
    fun `create stores a draft with totals computed per line`() = runBlocking<Unit> {
        val inv = service.create(sampleInvoice())
        assertEquals(InvoiceStatus.DRAFT, inv.status)
        assertNull(inv.number)
        // 10 x 80.00 at 20% = 800.00 net, 160.00 tax; 25.00 hosting untaxed
        assertEquals(82_500, inv.subtotalMinor)
        assertEquals(16_000, inv.taxMinor)
        assertEquals(98_500, inv.totalMinor)
        assertEquals(0, inv.paidMinor)
        assertEquals(98_500, inv.balanceMinor)
    }

    @Test
    fun `lines come back in the order they were sent`() = runBlocking<Unit> {
        val inv = service.create(sampleInvoice(lines = listOf(NewLine("b", 1, 1, 0), NewLine("a", 1, 2, 0), NewLine("c", 1, 3, 0))))
        assertEquals(listOf("b", "a", "c"), service.get(inv.id).lines.map { it.description })
        assertEquals(listOf(1, 2, 3), inv.lines.map { it.position })
    }

    @Test
    fun `invalid input is rejected with every problem listed`() = runBlocking<Unit> {
        val e = assertFailsWith<InvoiceException.Invalid> {
            service.create(sampleInvoice().copy(customerName = "", currency = "euro"))
        }
        assertEquals(2, e.problems.size)
    }

    @Test
    fun `nothing is written when validation fails`() = runBlocking<Unit> {
        runCatching { service.create(sampleInvoice(lines = emptyList())) }
        assertTrue(service.list(null).isEmpty())
    }

    @Test
    fun `get on an unknown id is not found`() {
        assertFailsWith<InvoiceException.NotFound> { runBlocking { service.get(UUID.randomUUID()) } }
    }

    @Test
    fun `issue assigns the next number and a timestamp`() = runBlocking<Unit> {
        val a = service.issue(service.create(sampleInvoice()).id)
        val b = service.issue(service.create(sampleInvoice()).id)
        assertEquals("INV-000001", a.number)
        assertEquals("INV-000002", b.number)
        assertEquals(InvoiceStatus.ISSUED, a.status)
        assertEquals(clock.instant(), a.issuedAt)
    }

    @Test
    fun `an invoice cannot be issued twice`() {
        assertFailsWith<InvoiceException.WrongState> {
            runBlocking {
                val inv = service.create(sampleInvoice())
                service.issue(inv.id)
                service.issue(inv.id)
            }
        }
    }

    @Test
    fun `a failed issue does not burn a number`() = runBlocking<Unit> {
        val first = service.create(sampleInvoice())
        service.issue(first.id)
        runCatching { service.issue(first.id) }
        val next = service.issue(service.create(sampleInvoice()).id)
        assertEquals("INV-000002", next.number)
    }

    @Test
    fun `list filters by status and newest comes first`() = runBlocking<Unit> {
        val a = service.create(sampleInvoice())
        clock.now = clock.now.plusSeconds(60)
        val b = service.create(sampleInvoice())
        service.issue(a.id)
        assertEquals(listOf(b.id, a.id), service.list(null).map { it.id })
        assertEquals(listOf(a.id), service.list(InvoiceStatus.ISSUED).map { it.id })
        assertEquals(listOf(b.id), service.list(InvoiceStatus.DRAFT).map { it.id })
    }

    @Test
    fun `list paginates`() = runBlocking<Unit> {
        repeat(5) { clock.now = clock.now.plusSeconds(1); service.create(sampleInvoice()) }
        assertEquals(2, service.list(null, limit = 2).size)
        assertEquals(3, service.list(null, limit = 10, offset = 2).size)
    }

    @Test
    fun `a draft can be voided`() = runBlocking<Unit> {
        val v = service.void(service.create(sampleInvoice()).id)
        assertEquals(InvoiceStatus.VOID, v.status)
    }

    @Test
    fun `a void invoice cannot be issued or paid`() = runBlocking<Unit> {
        val v = service.void(service.create(sampleInvoice()).id)
        assertFailsWith<InvoiceException.WrongState> { service.issue(v.id) }
        assertFailsWith<InvoiceException.WrongState> { service.recordPayment(v.id, NewPayment(100, "card", null)) }
    }

    @Test
    fun `an invoice with a payment cannot be voided`() = runBlocking<Unit> {
        val inv = service.issue(service.create(sampleInvoice()).id)
        service.recordPayment(inv.id, NewPayment(100, "card", null))
        assertFailsWith<InvoiceException.WrongState> { service.void(inv.id) }
    }

    @Test
    fun `a draft cannot be paid`() = runBlocking<Unit> {
        val inv = service.create(sampleInvoice())
        assertFailsWith<InvoiceException.WrongState> { service.recordPayment(inv.id, NewPayment(100, "card", null)) }
    }

    @Test
    fun `a partial payment leaves the balance and marks the invoice partially paid`() = runBlocking<Unit> {
        val inv = service.issue(service.create(sampleInvoice()).id)
        service.recordPayment(inv.id, NewPayment(30_000, "bank", "ref-1"))
        val after = service.get(inv.id)
        assertEquals(InvoiceStatus.PARTIALLY_PAID, after.status)
        assertEquals(30_000, after.paidMinor)
        assertEquals(68_500, after.balanceMinor)
    }

    @Test
    fun `payments in instalments settle the invoice exactly`() = runBlocking<Unit> {
        val inv = service.issue(service.create(sampleInvoice()).id)
        service.recordPayment(inv.id, NewPayment(50_000, "bank", null))
        service.recordPayment(inv.id, NewPayment(48_500, "bank", null))
        val after = service.get(inv.id)
        assertEquals(InvoiceStatus.PAID, after.status)
        assertEquals(0, after.balanceMinor)
        assertEquals(2, service.payments(inv.id).size)
    }

    @Test
    fun `paying more than the balance is refused and changes nothing`() = runBlocking<Unit> {
        val inv = service.issue(service.create(sampleInvoice()).id)
        service.recordPayment(inv.id, NewPayment(90_000, "bank", null))
        val e = assertFailsWith<InvoiceException.Overpayment> {
            service.recordPayment(inv.id, NewPayment(8_501, "bank", null))
        }
        assertEquals(8_500, e.balanceMinor)
        assertEquals(1, service.payments(inv.id).size)
        assertEquals(90_000, service.get(inv.id).paidMinor)
    }

    @Test
    fun `zero and negative payments are refused`() = runBlocking<Unit> {
        val inv = service.issue(service.create(sampleInvoice()).id)
        assertFailsWith<InvoiceException.Invalid> { service.recordPayment(inv.id, NewPayment(0, "bank", null)) }
        assertFailsWith<InvoiceException.Invalid> { service.recordPayment(inv.id, NewPayment(-5, "bank", null)) }
    }

    @Test
    fun `a paid invoice takes no further payment`() = runBlocking<Unit> {
        val inv = service.issue(service.create(sampleInvoice()).id)
        service.recordPayment(inv.id, NewPayment(98_500, "bank", null))
        assertFailsWith<InvoiceException.WrongState> { service.recordPayment(inv.id, NewPayment(1, "bank", null)) }
    }

    @Test
    fun `payment history keeps method and reference`() = runBlocking<Unit> {
        val inv = service.issue(service.create(sampleInvoice()).id)
        service.recordPayment(inv.id, NewPayment(1_000, " card ", "txn-77"))
        val p = service.payments(inv.id).single()
        assertEquals("card", p.method)
        assertEquals("txn-77", p.reference)
        assertNotNull(p.id)
    }

    @Test
    fun `payments with identical timestamps keep the order they were recorded in`() = runBlocking<Unit> {
        val inv = service.issue(service.create(sampleInvoice()).id)
        val amounts = (1L..12L).toList()
        amounts.forEach { service.recordPayment(inv.id, NewPayment(it, "bank", null)) }
        assertEquals(amounts, service.payments(inv.id).map { it.amountMinor })
    }
}
