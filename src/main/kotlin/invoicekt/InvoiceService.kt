package invoicekt

import java.sql.Connection
import java.time.Clock
import java.util.UUID

class InvoiceService(private val db: Db, private val clock: Clock = Clock.systemUTC()) {

    suspend fun create(new: NewInvoice): Invoice = db.tx { c -> createIn(c, new) }

    fun createIn(c: Connection, new: NewInvoice): Invoice {
        val problems = InvoiceRules.validate(new)
        if (problems.isNotEmpty()) throw InvoiceException.Invalid(problems)
        val lines = new.lines.mapIndexed { i, l ->
            val a = amountsFor(l.quantity, l.unitPriceMinor, l.taxBps)
            InvoiceLine(i + 1, l.description.trim(), l.quantity, l.unitPriceMinor, l.taxBps, a.netMinor, a.taxMinor)
        }
        val totals = totalsOf(lines.map { LineAmounts(it.netMinor, it.taxMinor) })
        val id = UUID.randomUUID()
        InvoiceRepository.insert(c, id, new, lines, totals, clock.instant())
        return InvoiceRepository.find(c, id)!!
    }

    suspend fun get(id: UUID): Invoice =
        db.tx { c -> InvoiceRepository.find(c, id) } ?: throw InvoiceException.NotFound(id)

    suspend fun list(status: InvoiceStatus?, limit: Int = 50, offset: Int = 0): List<Invoice> =
        db.tx { c -> InvoiceRepository.list(c, status, limit.coerceIn(1, 200), offset.coerceAtLeast(0)) }

    suspend fun issue(id: UUID): Invoice = db.tx { c ->
        val inv = InvoiceRepository.find(c, id, forUpdate = true) ?: throw InvoiceException.NotFound(id)
        if (inv.status != InvoiceStatus.DRAFT) throw InvoiceException.WrongState("only a draft can be issued, this one is ${inv.status}")
        InvoiceRepository.markIssued(c, id, InvoiceRepository.nextNumber(c), clock.instant())
        InvoiceRepository.find(c, id)!!
    }

    suspend fun void(id: UUID): Invoice = db.tx { c ->
        val inv = InvoiceRepository.find(c, id, forUpdate = true) ?: throw InvoiceException.NotFound(id)
        if (inv.paidMinor > 0) throw InvoiceException.WrongState("an invoice with payments cannot be voided")
        if (inv.status == InvoiceStatus.VOID) throw InvoiceException.WrongState("already void")
        InvoiceRepository.setStatus(c, id, InvoiceStatus.VOID)
        InvoiceRepository.find(c, id)!!
    }

    suspend fun recordPayment(id: UUID, p: NewPayment): Payment = db.tx { c -> recordPaymentIn(c, id, p) }

    fun recordPaymentIn(c: Connection, id: UUID, p: NewPayment): Payment {
        if (p.amountMinor <= 0) throw InvoiceException.Invalid(listOf("amountMinor must be positive"))
        if (p.method.isBlank()) throw InvoiceException.Invalid(listOf("method is required"))
        // Lock the row first: two payments reading the same balance would both fit and one would be lost.
        val inv = InvoiceRepository.find(c, id, forUpdate = true) ?: throw InvoiceException.NotFound(id)
        if (!inv.status.acceptsPayment) throw InvoiceException.WrongState("cannot pay an invoice in status ${inv.status}")
        if (p.amountMinor > inv.balanceMinor) throw InvoiceException.Overpayment(inv.balanceMinor)
        val paidAfter = inv.paidMinor + p.amountMinor
        val payment = Payment(UUID.randomUUID(), id, p.amountMinor, p.method.trim(), p.reference, clock.instant())
        InvoiceRepository.insertPayment(c, payment)
        InvoiceRepository.setPaid(c, id, paidAfter, InvoiceRules.statusAfterPayment(inv.status, inv.totalMinor, paidAfter))
        return payment
    }

    suspend fun payments(id: UUID): List<Payment> = db.tx { c ->
        InvoiceRepository.find(c, id) ?: throw InvoiceException.NotFound(id)
        InvoiceRepository.payments(c, id)
    }
}
