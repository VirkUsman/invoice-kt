package invoicekt

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HttpApiTest : DbTest() {

    private val deps by lazy { Deps(db, service, IdempotentExecutor(db, clock)) }

    private fun api(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { module(deps) }
        block()
    }

    private val invoiceJson = """
        {"customerName":"Northwind GmbH","customerEmail":"billing@northwind.example","currency":"EUR",
         "dueDate":"2026-12-31",
         "lines":[{"description":"Design work","quantity":10,"unitPriceMinor":8000,"taxBps":2000},
                  {"description":"Hosting","quantity":1,"unitPriceMinor":2500}]}
    """.trimIndent()

    private suspend fun HttpClient.postJson(path: String, body: String, key: String? = null): HttpResponse =
        post(path) {
            contentType(ContentType.Application.Json)
            if (key != null) header("Idempotency-Key", key)
            setBody(body)
        }

    private suspend fun HttpResponse.obj(): JsonObject = Json.parseToJsonElement(bodyAsText()).jsonObject
    private suspend fun HttpResponse.id(): String = obj()["id"]!!.jsonPrimitive.content

    private suspend fun HttpClient.issuedInvoiceId(): String {
        val id = postJson("/invoices", invoiceJson).id()
        post("/invoices/$id/issue")
        return id
    }

    @Test
    fun `health answers ok`() = api {
        val r = client.get("/health")
        assertEquals(HttpStatusCode.OK, r.status)
        assertTrue(r.bodyAsText().contains("ok"))
    }

    @Test
    fun `create answers 201 with computed totals`() = api {
        val r = client.postJson("/invoices", invoiceJson)
        assertEquals(HttpStatusCode.Created, r.status)
        val o = r.obj()
        assertEquals(98_500, o["totalMinor"]!!.jsonPrimitive.long)
        assertEquals(16_000, o["taxMinor"]!!.jsonPrimitive.long)
        assertEquals("DRAFT", o["status"]!!.jsonPrimitive.content)
        assertEquals(2, o["lines"]!!.jsonArray.size)
    }

    @Test
    fun `validation problems answer 422 with a list`() = api {
        val r = client.postJson("/invoices", invoiceJson.replace("EUR", "euro").replace("billing@northwind.example", "x"))
        assertEquals(HttpStatusCode.UnprocessableEntity, r.status)
        assertEquals(2, r.obj()["details"]!!.jsonArray.size)
    }

    @Test
    fun `malformed JSON answers 400`() = api {
        assertEquals(HttpStatusCode.BadRequest, client.postJson("/invoices", "{nope").status)
    }

    @Test
    fun `an unknown field answers 400 rather than being ignored`() = api {
        assertEquals(HttpStatusCode.BadRequest, client.postJson("/invoices", invoiceJson.replace("\"currency\"", "\"colour\":\"red\",\"currency\"")).status)
    }

    @Test
    fun `a bad due date answers 422`() = api {
        assertEquals(HttpStatusCode.UnprocessableEntity, client.postJson("/invoices", invoiceJson.replace("2026-12-31", "31/12/2026")).status)
    }

    @Test
    fun `an unknown invoice answers 404 and a bad id answers 400`() = api {
        assertEquals(HttpStatusCode.NotFound, client.get("/invoices/00000000-0000-0000-0000-000000000000").status)
        assertEquals(HttpStatusCode.BadRequest, client.get("/invoices/not-a-uuid").status)
    }

    @Test
    fun `issue answers 200 with a number, a second issue answers 409`() = api {
        val id = client.postJson("/invoices", invoiceJson).id()
        val first = client.post("/invoices/$id/issue")
        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals("INV-000001", first.obj()["number"]!!.jsonPrimitive.content)
        assertEquals(HttpStatusCode.Conflict, client.post("/invoices/$id/issue").status)
    }

    @Test
    fun `a payment answers 201 and moves the invoice to partially paid`() = api {
        val id = client.issuedInvoiceId()
        val r = client.postJson("/invoices/$id/payments", """{"amountMinor":40000,"method":"bank","reference":"wire-9"}""")
        assertEquals(HttpStatusCode.Created, r.status)
        val inv = client.get("/invoices/$id").obj()
        assertEquals("PARTIALLY_PAID", inv["status"]!!.jsonPrimitive.content)
        assertEquals(58_500, inv["balanceMinor"]!!.jsonPrimitive.long)
    }

    @Test
    fun `an overpayment answers 409`() = api {
        val id = client.issuedInvoiceId()
        assertEquals(HttpStatusCode.Conflict, client.postJson("/invoices/$id/payments", """{"amountMinor":98501,"method":"bank"}""").status)
    }

    @Test
    fun `payment history lists what was recorded`() = api {
        val id = client.issuedInvoiceId()
        client.postJson("/invoices/$id/payments", """{"amountMinor":100,"method":"card"}""")
        client.postJson("/invoices/$id/payments", """{"amountMinor":200,"method":"card"}""")
        val list = Json.parseToJsonElement(client.get("/invoices/$id/payments").bodyAsText()) as JsonArray
        assertEquals(listOf(100L, 200L), list.map { it.jsonObject["amountMinor"]!!.jsonPrimitive.long })
    }

    @Test
    fun `list filters by status and rejects an unknown status`() = api {
        client.issuedInvoiceId()
        client.postJson("/invoices", invoiceJson)
        assertEquals(1, (Json.parseToJsonElement(client.get("/invoices?status=issued").bodyAsText()) as JsonArray).size)
        assertEquals(2, (Json.parseToJsonElement(client.get("/invoices").bodyAsText()) as JsonArray).size)
        assertEquals(HttpStatusCode.BadRequest, client.get("/invoices?status=lost").status)
    }

    @Test
    fun `void answers 200 for a draft and 409 once money has arrived`() = api {
        val draft = client.postJson("/invoices", invoiceJson).id()
        assertEquals(HttpStatusCode.OK, client.post("/invoices/$draft/void").status)
        val paid = client.issuedInvoiceId()
        client.postJson("/invoices/$paid/payments", """{"amountMinor":1,"method":"cash"}""")
        assertEquals(HttpStatusCode.Conflict, client.post("/invoices/$paid/void").status)
    }

    @Test
    fun `a retried create with the same key returns the same invoice and marks the replay`() = api {
        val first = client.postJson("/invoices", invoiceJson, key = "create-1")
        val second = client.postJson("/invoices", invoiceJson, key = "create-1")
        assertEquals(HttpStatusCode.Created, second.status)
        assertEquals(first.id(), second.id())
        assertEquals("true", second.headers["Idempotent-Replayed"])
        assertNull(first.headers["Idempotent-Replayed"])
        assertEquals(1, service.list(null).size)
    }

    @Test
    fun `reusing a key for a different body answers 422`() = api {
        client.postJson("/invoices", invoiceJson, key = "k")
        assertEquals(HttpStatusCode.UnprocessableEntity, client.postJson("/invoices", invoiceJson.replace("Hosting", "Support"), key = "k").status)
    }

    @Test
    fun `a retried payment with the same key is recorded once`() = api {
        val id = client.issuedInvoiceId()
        val body = """{"amountMinor":25000,"method":"bank"}"""
        val a = client.postJson("/invoices/$id/payments", body, key = "pay-1")
        val b = client.postJson("/invoices/$id/payments", body, key = "pay-1")
        assertEquals(a.id(), b.id())
        assertEquals(25_000, service.get(java.util.UUID.fromString(id)).paidMinor)
        assertEquals(1, service.payments(java.util.UUID.fromString(id)).size)
    }

    @Test
    fun `a payment refused for overpaying does not poison its key`() = api {
        val id = client.issuedInvoiceId()
        assertEquals(HttpStatusCode.Conflict, client.postJson("/invoices/$id/payments", """{"amountMinor":999999,"method":"bank"}""", key = "pay-2").status)
        assertEquals(HttpStatusCode.Created, client.postJson("/invoices/$id/payments", """{"amountMinor":1000,"method":"bank"}""", key = "pay-2").status)
    }

    @Test
    fun `two different keys with the same body are two payments`() = api {
        val id = client.issuedInvoiceId()
        val body = """{"amountMinor":500,"method":"bank"}"""
        client.postJson("/invoices/$id/payments", body, key = "a")
        client.postJson("/invoices/$id/payments", body, key = "b")
        assertEquals(1_000, service.get(java.util.UUID.fromString(id)).paidMinor)
    }

    @Test
    fun `an empty key is refused`() = api {
        assertEquals(HttpStatusCode.UnprocessableEntity, client.postJson("/invoices", invoiceJson, key = " ").status)
    }

    @Test
    fun `eight parallel requests with one key create one invoice`() = runBlocking<Unit> {
        testApplication {
            application { module(deps) }
            val results = List(8) {
                async(Dispatchers.Default) { client.postJson("/invoices", invoiceJson, key = "burst") }
            }.awaitAll()
            assertTrue(results.all { it.status == HttpStatusCode.Created })
            assertEquals(1, results.map { it.id() }.toSet().size)
            assertEquals(1, service.list(null).size)
        }
    }
}
