package invoicekt

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConcurrencyTest : DbTest() {

    private suspend fun issued(total: Long): Invoice =
        service.issue(service.create(sampleInvoice(lines = listOf(NewLine("Retainer", 1, total, 0)))).id)

    /**
     * Runs `n` blocks at the same instant, one thread each. The barrier blocks
     * its thread, so the pool must be as large as the party: on Dispatchers.Default
     * a 4 CPU runner has 4 threads and a party of 10 waits forever.
     */
    private suspend fun <T> together(n: Int, block: suspend (Int) -> T): List<Result<T>> =
        Executors.newFixedThreadPool(n).asCoroutineDispatcher().use { pool ->
            val barrier = CyclicBarrier(n)
            List(n) { i ->
                CoroutineScope(pool).async {
                    barrier.await()
                    runCatching { block(i) }
                }
            }.awaitAll()
        }

    /** Fires the payments at the same instant and returns how many succeeded. */
    private suspend fun race(inv: Invoice, amounts: List<Long>): Int =
        together(amounts.size) { i -> service.recordPayment(inv.id, NewPayment(amounts[i], "bank", null)) }
            .count { it.isSuccess }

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
        val results = together(6) { service.issue(inv.id) }
        assertEquals(1, results.count { it.isSuccess })
        assertEquals("INV-000001", service.get(inv.id).number)
    }
}
