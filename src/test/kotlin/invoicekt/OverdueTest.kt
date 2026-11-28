package invoicekt

import kotlinx.coroutines.runBlocking
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class OverdueTest : DbTest() {
    private val sweeper by lazy { OverdueSweeper(db, clock) }
    private val due = LocalDate.of(2026, 11, 10)

    private suspend fun issued(due: LocalDate = this.due) =
        service.issue(service.create(sampleInvoice(due = due)).id)

    private fun at(date: String) { clock.now = java.time.Instant.parse("${date}T08:00:00Z") }

    @Test
    fun `nothing changes on the due date itself`() = runBlocking<Unit> {
        val inv = issued()
        at("2026-11-10")
        assertEquals(0, sweeper.sweep())
        assertEquals(InvoiceStatus.ISSUED, service.get(inv.id).status)
    }

    @Test
    fun `the day after the due date an issued invoice becomes overdue`() = runBlocking<Unit> {
        val inv = issued()
        at("2026-11-11")
        assertEquals(1, sweeper.sweep())
        assertEquals(InvoiceStatus.OVERDUE, service.get(inv.id).status)
    }

    @Test
    fun `a partially paid invoice becomes overdue and keeps its payments`() = runBlocking<Unit> {
        val inv = issued()
        service.recordPayment(inv.id, NewPayment(10_000, "bank", null))
        at("2026-12-01")
        sweeper.sweep()
        val after = service.get(inv.id)
        assertEquals(InvoiceStatus.OVERDUE, after.status)
        assertEquals(10_000, after.paidMinor)
    }

    @Test
    fun `drafts, paid and void invoices are left alone`() = runBlocking<Unit> {
        val draft = service.create(sampleInvoice(due = due))
        val paid = issued().also { service.recordPayment(it.id, NewPayment(98_500, "bank", null)) }
        val void = service.void(service.create(sampleInvoice(due = due)).id)
        at("2026-12-01")
        assertEquals(0, sweeper.sweep())
        assertEquals(InvoiceStatus.DRAFT, service.get(draft.id).status)
        assertEquals(InvoiceStatus.PAID, service.get(paid.id).status)
        assertEquals(InvoiceStatus.VOID, service.get(void.id).status)
    }

    @Test
    fun `a second sweep finds nothing more to do`() = runBlocking<Unit> {
        issued(); issued()
        at("2026-12-01")
        assertEquals(2, sweeper.sweep())
        assertEquals(0, sweeper.sweep())
    }

    @Test
    fun `only invoices past due are swept when dates differ`() = runBlocking<Unit> {
        val early = issued(LocalDate.of(2026, 11, 5))
        val late = issued(LocalDate.of(2026, 12, 5))
        at("2026-11-20")
        assertEquals(1, sweeper.sweep())
        assertEquals(InvoiceStatus.OVERDUE, service.get(early.id).status)
        assertEquals(InvoiceStatus.ISSUED, service.get(late.id).status)
    }

    @Test
    fun `an overdue invoice can still be part paid and then settled`() = runBlocking<Unit> {
        val inv = issued()
        at("2026-12-01")
        sweeper.sweep()
        service.recordPayment(inv.id, NewPayment(50_000, "bank", null))
        assertEquals(InvoiceStatus.OVERDUE, service.get(inv.id).status)
        service.recordPayment(inv.id, NewPayment(48_500, "bank", null))
        assertEquals(InvoiceStatus.PAID, service.get(inv.id).status)
    }
}
