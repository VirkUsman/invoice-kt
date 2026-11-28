package invoicekt

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.header
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.sql.Connection
import java.util.UUID

val AppJson = Json { encodeDefaults = true }

class Deps(val db: Db, val service: InvoiceService, val idempotency: IdempotentExecutor)

fun Application.module(deps: Deps) {
    install(ContentNegotiation) { json(AppJson) }
    install(StatusPages) {
        exception<InvoiceException.Invalid> { call, e -> call.respond(HttpStatusCode.UnprocessableEntity, ErrorResponse("invalid request", e.problems)) }
        exception<InvoiceException.NotFound> { call, e -> call.respond(HttpStatusCode.NotFound, ErrorResponse(e.message!!)) }
        exception<InvoiceException.WrongState> { call, e -> call.respond(HttpStatusCode.Conflict, ErrorResponse(e.message!!)) }
        exception<InvoiceException.Overpayment> { call, e -> call.respond(HttpStatusCode.Conflict, ErrorResponse(e.message!!)) }
        exception<InvoiceException.KeyReuse> { call, e -> call.respond(HttpStatusCode.UnprocessableEntity, ErrorResponse(e.message!!)) }
        exception<SerializationException> { call, _ -> call.respond(HttpStatusCode.BadRequest, ErrorResponse("malformed JSON body")) }
        exception<BadRequestException> { call, _ -> call.respond(HttpStatusCode.BadRequest, ErrorResponse("bad request")) }
    }
    routing {
        get("/health") { call.respond(mapOf("status" to "ok")) }
        invoiceRoutes(deps)
    }
}

private fun ApplicationCall.invoiceId(): UUID =
    runCatching { UUID.fromString(parameters["id"]) }.getOrElse { throw BadRequestException("bad invoice id") }

private suspend fun ApplicationCall.respondStored(r: StoredResponse, replayed: Boolean) {
    if (replayed) response.header("Idempotent-Replayed", "true")
    respondText(r.body, ContentType.Application.Json, HttpStatusCode.fromValue(r.status))
}

/** Runs `work` once per Idempotency-Key when the header is present, otherwise just runs it. */
private suspend fun ApplicationCall.idempotent(deps: Deps, scope: String, body: String, work: (Connection) -> StoredResponse) {
    val key = request.header("Idempotency-Key")?.trim()
    if (key == null) {
        respondStored(deps.db.tx(work), replayed = false)
        return
    }
    if (key.isEmpty() || key.length > 200) throw InvoiceException.Invalid(listOf("Idempotency-Key must be 1 to 200 characters"))
    val done = deps.idempotency.execute(key, scope, body, work)
    respondStored(done.response, done.replayed)
}

private fun Application.invoiceRoutes(deps: Deps) = routing {
    val service = deps.service
    route("/invoices") {
        post {
            val body = call.receiveText()
            val req = AppJson.decodeFromString<CreateInvoiceRequest>(body)
            call.idempotent(deps, "POST /invoices", body) { c ->
                val inv = service.createIn(c, req.toDomain())
                StoredResponse(201, AppJson.encodeToString(inv.toResponse()))
            }
        }
        get {
            val status = call.request.queryParameters["status"]?.let {
                runCatching { InvoiceStatus.valueOf(it.uppercase()) }.getOrElse { throw BadRequestException("unknown status") }
            }
            val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 50
            val offset = call.request.queryParameters["offset"]?.toIntOrNull() ?: 0
            call.respond(service.list(status, limit, offset).map { it.toResponse() })
        }
        get("/{id}") { call.respond(service.get(call.invoiceId()).toResponse()) }
        post("/{id}/issue") { call.respond(service.issue(call.invoiceId()).toResponse()) }
        post("/{id}/void") { call.respond(service.void(call.invoiceId()).toResponse()) }
        get("/{id}/payments") { call.respond(service.payments(call.invoiceId()).map { it.toResponse() }) }
        post("/{id}/payments") {
            val id = call.invoiceId()
            val body = call.receiveText()
            val req = AppJson.decodeFromString<PaymentRequest>(body)
            call.idempotent(deps, "POST /invoices/$id/payments", body) { c ->
                val p = service.recordPaymentIn(c, id, req.toDomain())
                StoredResponse(201, AppJson.encodeToString(p.toResponse()))
            }
        }
    }
}
