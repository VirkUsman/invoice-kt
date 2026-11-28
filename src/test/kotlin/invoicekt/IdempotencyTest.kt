package invoicekt

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IdempotencyTest : DbTest() {
    private val exec by lazy { IdempotentExecutor(db, clock) }
    private val ran = AtomicInteger()

    private fun work(body: String = "created") = { _: java.sql.Connection ->
        ran.incrementAndGet()
        StoredResponse(201, body)
    }

    @Test
    fun `first call runs the work and is not a replay`() = runBlocking<Unit> {
        val r = exec.execute("k1", "POST /invoices", "{}", work())
        assertFalse(r.replayed)
        assertEquals(201, r.response.status)
        assertEquals(1, ran.get())
    }

    @Test
    fun `same key and body replays the stored response without running the work`() = runBlocking<Unit> {
        exec.execute("k1", "POST /invoices", "{}", work("first"))
        val r = exec.execute("k1", "POST /invoices", "{}", work("second"))
        assertTrue(r.replayed)
        assertEquals("first", r.response.body)
        assertEquals(1, ran.get())
    }

    @Test
    fun `same key with a different body is refused`() = runBlocking<Unit> {
        exec.execute("k1", "POST /invoices", """{"a":1}""", work())
        assertFailsWith<InvoiceException.KeyReuse> { exec.execute("k1", "POST /invoices", """{"a":2}""", work()) }
        assertEquals(1, ran.get())
    }

    @Test
    fun `same key on a different endpoint is refused`() = runBlocking<Unit> {
        exec.execute("k1", "POST /invoices", "{}", work())
        assertFailsWith<InvoiceException.KeyReuse> { exec.execute("k1", "POST /invoices/x/payments", "{}", work()) }
    }

    @Test
    fun `different keys are independent`() = runBlocking<Unit> {
        exec.execute("k1", "POST /invoices", "{}", work())
        val r = exec.execute("k2", "POST /invoices", "{}", work())
        assertFalse(r.replayed)
        assertEquals(2, ran.get())
    }

    @Test
    fun `a failed attempt leaves no key behind, so the retry runs`() = runBlocking<Unit> {
        assertFailsWith<IllegalStateException> {
            exec.execute("k1", "POST /invoices", "{}") { error("boom") }
        }
        val r = exec.execute("k1", "POST /invoices", "{}", work())
        assertFalse(r.replayed)
        assertEquals(1, ran.get())
    }

    @Test
    fun `work and key commit together, so a rolled back create is not remembered`() = runBlocking<Unit> {
        runCatching {
            exec.execute("k1", "POST /invoices", "{}") { c ->
                service.createIn(c, sampleInvoice())
                error("fail after insert")
            }
        }
        assertTrue(service.list(null).isEmpty())
        val r = exec.execute("k1", "POST /invoices", "{}") { c ->
            service.createIn(c, sampleInvoice())
            StoredResponse(201, "ok")
        }
        assertFalse(r.replayed)
        assertEquals(1, service.list(null).size)
    }

    @Test
    fun `ten simultaneous retries run the work once and agree on the answer`() = runBlocking<Unit> {
        val results = List(10) {
            async(Dispatchers.Default) {
                exec.execute("same", "POST /invoices", "{}") { c ->
                    ran.incrementAndGet()
                    service.createIn(c, sampleInvoice())
                    Thread.sleep(50)
                    StoredResponse(201, "the one answer")
                }
            }
        }.awaitAll()
        assertEquals(1, ran.get())
        assertEquals(1, results.count { !it.replayed })
        assertTrue(results.all { it.response.body == "the one answer" })
        assertEquals(1, service.list(null).size)
    }

    @Test
    fun `the hash depends on scope and body`() {
        assertEquals(IdempotentExecutor.sha256("a\nb"), IdempotentExecutor.sha256("a\nb"))
        assertFalse(IdempotentExecutor.sha256("a\nb") == IdempotentExecutor.sha256("a\nc"))
        assertEquals(64, IdempotentExecutor.sha256("x").length)
    }
}
