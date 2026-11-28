package invoicekt

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

enum class InvoiceStatus {
    DRAFT, ISSUED, PARTIALLY_PAID, PAID, OVERDUE, VOID;

    /** Statuses in which a payment can still be recorded. */
    val acceptsPayment: Boolean
        get() = this == ISSUED || this == PARTIALLY_PAID || this == OVERDUE

    /** Statuses the overdue sweep looks at. */
    val canBecomeOverdue: Boolean
        get() = this == ISSUED || this == PARTIALLY_PAID
}

data class InvoiceLine(
    val position: Int,
    val description: String,
    val quantity: Int,
    val unitPriceMinor: Long,
    val taxBps: Int,
    val netMinor: Long,
    val taxMinor: Long,
)

data class Invoice(
    val id: UUID,
    val number: String?,
    val customerName: String,
    val customerEmail: String,
    val currency: String,
    val status: InvoiceStatus,
    val dueDate: LocalDate,
    val subtotalMinor: Long,
    val taxMinor: Long,
    val totalMinor: Long,
    val paidMinor: Long,
    val lines: List<InvoiceLine>,
    val createdAt: Instant,
    val issuedAt: Instant?,
) {
    val balanceMinor: Long get() = totalMinor - paidMinor
}

data class Payment(
    val id: UUID,
    val invoiceId: UUID,
    val amountMinor: Long,
    val method: String,
    val reference: String?,
    val receivedAt: Instant,
)

data class NewLine(val description: String, val quantity: Int, val unitPriceMinor: Long, val taxBps: Int)

data class NewInvoice(
    val customerName: String,
    val customerEmail: String,
    val currency: String,
    val dueDate: LocalDate,
    val lines: List<NewLine>,
)

data class NewPayment(val amountMinor: Long, val method: String, val reference: String?)

/** Pure rules, kept apart from the database so they can be unit tested. */
object InvoiceRules {
    /** Status after paying `paidAfter` of `total`, given the status before the payment. */
    fun statusAfterPayment(before: InvoiceStatus, total: Long, paidAfter: Long): InvoiceStatus {
        require(before.acceptsPayment) { "cannot pay an invoice in status $before" }
        return when {
            paidAfter >= total -> InvoiceStatus.PAID
            before == InvoiceStatus.OVERDUE -> InvoiceStatus.OVERDUE
            else -> InvoiceStatus.PARTIALLY_PAID
        }
    }

    fun isOverdue(status: InvoiceStatus, dueDate: LocalDate, today: LocalDate): Boolean =
        status.canBecomeOverdue && today.isAfter(dueDate)

    fun validate(new: NewInvoice): List<String> {
        val problems = mutableListOf<String>()
        if (new.customerName.isBlank()) problems += "customerName is required"
        if (!EMAIL.matches(new.customerEmail)) problems += "customerEmail is not an email address"
        if (!CURRENCY.matches(new.currency)) problems += "currency must be a 3 letter upper case code"
        if (new.lines.isEmpty()) problems += "at least one line is required"
        if (new.lines.size > MAX_LINES) problems += "at most $MAX_LINES lines are allowed"
        new.lines.forEachIndexed { i, l ->
            if (l.description.isBlank()) problems += "lines[$i].description is required"
            if (l.quantity <= 0) problems += "lines[$i].quantity must be positive"
            if (l.unitPriceMinor < 0) problems += "lines[$i].unitPriceMinor must not be negative"
            if (l.taxBps !in 0..Money.MAX_TAX_BPS) problems += "lines[$i].taxBps must be between 0 and 10000"
        }
        return problems
    }

    const val MAX_LINES = 200
    private val EMAIL = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
    private val CURRENCY = Regex("^[A-Z]{3}$")
}

sealed class InvoiceException(message: String) : RuntimeException(message) {
    class NotFound(id: UUID) : InvoiceException("invoice $id not found")
    class Invalid(val problems: List<String>) : InvoiceException(problems.joinToString("; "))
    class WrongState(message: String) : InvoiceException(message)
    class Overpayment(val balanceMinor: Long) : InvoiceException("payment exceeds the balance of $balanceMinor")
    class KeyReuse(key: String) : InvoiceException("idempotency key $key was used with a different request")
}
