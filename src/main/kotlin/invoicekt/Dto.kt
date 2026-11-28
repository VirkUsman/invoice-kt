package invoicekt

import kotlinx.serialization.Serializable
import java.time.LocalDate

@Serializable
data class LineRequest(val description: String, val quantity: Int, val unitPriceMinor: Long, val taxBps: Int = 0)

@Serializable
data class CreateInvoiceRequest(
    val customerName: String,
    val customerEmail: String,
    val currency: String,
    val dueDate: String,
    val lines: List<LineRequest>,
) {
    fun toDomain(): NewInvoice {
        val due = try {
            LocalDate.parse(dueDate)
        } catch (e: java.time.format.DateTimeParseException) {
            throw InvoiceException.Invalid(listOf("dueDate must be an ISO date such as 2026-12-31"))
        }
        return NewInvoice(customerName, customerEmail, currency, due, lines.map { NewLine(it.description, it.quantity, it.unitPriceMinor, it.taxBps) })
    }
}

@Serializable
data class PaymentRequest(val amountMinor: Long, val method: String, val reference: String? = null) {
    fun toDomain() = NewPayment(amountMinor, method, reference)
}

@Serializable
data class LineResponse(
    val position: Int,
    val description: String,
    val quantity: Int,
    val unitPriceMinor: Long,
    val taxBps: Int,
    val netMinor: Long,
    val taxMinor: Long,
)

@Serializable
data class InvoiceResponse(
    val id: String,
    val number: String?,
    val status: String,
    val customerName: String,
    val customerEmail: String,
    val currency: String,
    val dueDate: String,
    val subtotalMinor: Long,
    val taxMinor: Long,
    val totalMinor: Long,
    val paidMinor: Long,
    val balanceMinor: Long,
    val lines: List<LineResponse>,
    val createdAt: String,
    val issuedAt: String?,
)

@Serializable
data class PaymentResponse(
    val id: String,
    val invoiceId: String,
    val amountMinor: Long,
    val method: String,
    val reference: String?,
    val receivedAt: String,
)

@Serializable
data class ErrorResponse(val error: String, val details: List<String> = emptyList())

fun Invoice.toResponse() = InvoiceResponse(
    id.toString(), number, status.name, customerName, customerEmail, currency, dueDate.toString(),
    subtotalMinor, taxMinor, totalMinor, paidMinor, balanceMinor,
    lines.map { LineResponse(it.position, it.description, it.quantity, it.unitPriceMinor, it.taxBps, it.netMinor, it.taxMinor) },
    createdAt.toString(), issuedAt?.toString(),
)

fun Payment.toResponse() =
    PaymentResponse(id.toString(), invoiceId.toString(), amountMinor, method, reference, receivedAt.toString())
