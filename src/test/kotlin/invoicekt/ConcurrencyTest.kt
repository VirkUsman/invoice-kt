package invoicekt

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CyclicBarrier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConcurrencyTest : DbTest() {

    private suspend fun issued(total: Long): Invoice =
        service.issue(service.create(sampleInvoice(lines = listOf(NewLine("Retainer", 1, total, 0)))).id)

    /** Fires `n` payments at the same instant and returns how many succeeded. */
    private suspend fun race(inv: Invoice, amounts: List<Long>): Int {
        val barrier = CyclicBarrier(amounts.size)
        val results = amounts.map { amt ->
            kotlinx.coroutines.CoroutineScope(Dispatchers.Default).async {
                barrier.await()
                runCatching { service.recordPayment(inv.id, NewPayment(amt, "bank", null)) }
            }
        }.awaitAll()
        return results.count { it.isSuccess }
    }

    @Test
    fun `two payments racing for the same balance, only one fits`() = runBlocking<Unit> {
        val inv = issued(1_000)
        val ok = race(inv, listOf(600, 600))
        val after = service.get(inv.id)
        assertEquals(1, ok)
        assertEquals(600, after.paidMinor)
        assertEquals(1, service.payments(inv.id).size)
    }

    @Test
    fun `paid total always equals the sum of recorded payments`() = runBlocking<Unit> {
        val inv = issued(10_000)
        race(inv, List(8) { 1_500L })
        val after = service.get(inv.id)
        val recorded = service.payments(inv.id).sumOf { it.amountMinor }
        assertEquals(recorded, after.paidMinor)
        assertTrue(after.paidMinor <= after.totalMinor)
    }

    @Test
    fun `payments that fit together all land and the invoice settles`() = runBlocking<Unit> {
        val inv = issued(1_000)
        val ok = race(inv, List(10) { 100L })
        assertEquals(10, ok)
        val after = service.get(inv.id)
        assertEquals(InvoiceStatus.PAID, after.status)
        assertEquals(1_000, after.paidMinor)
    }

    @Test
    fun `racing issue calls hand out one number`() = runBlocking<Unit> {
        val inv = service.create(sampleInvoice())
        val barrier = CyclicBarrier(6)
        val results = List(6) {
            kotlinx.coroutines.CoroutineScope(Dispatchers.Default).async {
                barrier.await()
                runCatching { service.issue(inv.id) }
            }
        }.awaitAll()
        assertEquals(1, results.count { it.isSuccess })
        assertEquals("INV-000001", service.get(inv.id).number)
    }
}
