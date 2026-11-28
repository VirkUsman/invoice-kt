package invoicekt

import java.sql.Connection
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Plain JDBC. Every function takes the caller's connection so the service owns the transaction. */
object InvoiceRepository {

    fun insert(c: Connection, id: UUID, new: NewInvoice, lines: List<InvoiceLine>, totals: Totals, now: Instant) {
        c.prepareStatement(
            """INSERT INTO invoices (id, customer_name, customer_email, currency, status, due_date,
               subtotal_minor, tax_minor, total_minor, created_at)
               VALUES (?, ?, ?, ?, 'DRAFT', ?, ?, ?, ?, ?)""",
        ).use { ps ->
            ps.setObject(1, id)
            ps.setString(2, new.customerName)
            ps.setString(3, new.customerEmail)
            ps.setString(4, new.currency)
            ps.setObject(5, new.dueDate)
            ps.setLong(6, totals.subtotalMinor)
            ps.setLong(7, totals.taxMinor)
            ps.setLong(8, totals.totalMinor)
            ps.setTimestamp(9, Timestamp.from(now))
            ps.executeUpdate()
        }
        c.prepareStatement(
            """INSERT INTO invoice_lines (invoice_id, position, description, quantity, unit_price_minor,
               tax_bps, net_minor, tax_minor) VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
        ).use { ps ->
            for (l in lines) {
                ps.setObject(1, id)
                ps.setInt(2, l.position)
                ps.setString(3, l.description)
                ps.setInt(4, l.quantity)
                ps.setLong(5, l.unitPriceMinor)
                ps.setInt(6, l.taxBps)
                ps.setLong(7, l.netMinor)
                ps.setLong(8, l.taxMinor)
                ps.addBatch()
            }
            ps.executeBatch()
        }
    }

    fun find(c: Connection, id: UUID, forUpdate: Boolean = false): Invoice? {
        val sql = "SELECT * FROM invoices WHERE id = ?" + if (forUpdate) " FOR UPDATE" else ""
        val header = c.prepareStatement(sql).use { ps ->
            ps.setObject(1, id)
            ps.executeQuery().use { rs -> if (rs.next()) rs.toInvoice(emptyList()) else null }
        } ?: return null
        return header.copy(lines = lines(c, id))
    }

    fun list(c: Connection, status: InvoiceStatus?, limit: Int, offset: Int): List<Invoice> {
        val where = if (status != null) "WHERE status = ?" else ""
        val headers = c.prepareStatement(
            "SELECT * FROM invoices $where ORDER BY created_at DESC, id LIMIT ? OFFSET ?",
        ).use { ps ->
            var i = 1
            if (status != null) ps.setString(i++, status.name)
            ps.setInt(i++, limit)
            ps.setInt(i, offset)
            ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.toInvoice(emptyList())) } }
        }
        return headers.map { it.copy(lines = lines(c, it.id)) }
    }

    private fun lines(c: Connection, id: UUID): List<InvoiceLine> =
        c.prepareStatement("SELECT * FROM invoice_lines WHERE invoice_id = ? ORDER BY position").use { ps ->
            ps.setObject(1, id)
            ps.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        add(
                            InvoiceLine(
                                rs.getInt("position"), rs.getString("description"), rs.getInt("quantity"),
                                rs.getLong("unit_price_minor"), rs.getInt("tax_bps"),
                                rs.getLong("net_minor"), rs.getLong("tax_minor"),
                            ),
                        )
                    }
                }
            }
        }

    fun nextNumber(c: Connection): String =
        c.createStatement().use { st ->
            st.executeQuery("SELECT nextval('invoice_number_seq')").use { rs ->
                rs.next()
                "INV-%06d".format(rs.getLong(1))
            }
        }

    fun markIssued(c: Connection, id: UUID, number: String, now: Instant) {
        c.prepareStatement("UPDATE invoices SET status = 'ISSUED', number = ?, issued_at = ? WHERE id = ?").use { ps ->
            ps.setString(1, number)
            ps.setTimestamp(2, Timestamp.from(now))
            ps.setObject(3, id)
            ps.executeUpdate()
        }
    }

    fun setStatus(c: Connection, id: UUID, status: InvoiceStatus) {
        c.prepareStatement("UPDATE invoices SET status = ? WHERE id = ?").use { ps ->
            ps.setString(1, status.name)
            ps.setObject(2, id)
            ps.executeUpdate()
        }
    }

    fun insertPayment(c: Connection, p: Payment) {
        c.prepareStatement(
            "INSERT INTO payments (id, invoice_id, amount_minor, method, reference, received_at) VALUES (?, ?, ?, ?, ?, ?)",
        ).use { ps ->
            ps.setObject(1, p.id)
            ps.setObject(2, p.invoiceId)
            ps.setLong(3, p.amountMinor)
            ps.setString(4, p.method)
            ps.setString(5, p.reference)
            ps.setTimestamp(6, Timestamp.from(p.receivedAt))
            ps.executeUpdate()
        }
    }

    fun setPaid(c: Connection, id: UUID, paidMinor: Long, status: InvoiceStatus) {
        c.prepareStatement("UPDATE invoices SET paid_minor = ?, status = ? WHERE id = ?").use { ps ->
            ps.setLong(1, paidMinor)
            ps.setString(2, status.name)
            ps.setObject(3, id)
            ps.executeUpdate()
        }
    }

    fun payments(c: Connection, invoiceId: UUID): List<Payment> =
        c.prepareStatement("SELECT * FROM payments WHERE invoice_id = ? ORDER BY received_at, id").use { ps ->
            ps.setObject(1, invoiceId)
            ps.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        add(
                            Payment(
                                rs.getObject("id", UUID::class.java), invoiceId, rs.getLong("amount_minor"),
                                rs.getString("method"), rs.getString("reference"),
                                rs.getTimestamp("received_at").toInstant(),
                            ),
                        )
                    }
                }
            }
        }

    private fun ResultSet.toInvoice(lines: List<InvoiceLine>) = Invoice(
        id = getObject("id", UUID::class.java),
        number = getString("number"),
        customerName = getString("customer_name"),
        customerEmail = getString("customer_email"),
        currency = getString("currency").trim(),
        status = InvoiceStatus.valueOf(getString("status")),
        dueDate = getObject("due_date", LocalDate::class.java),
        subtotalMinor = getLong("subtotal_minor"),
        taxMinor = getLong("tax_minor"),
        totalMinor = getLong("total_minor"),
        paidMinor = getLong("paid_minor"),
        lines = lines,
        createdAt = getTimestamp("created_at").toInstant(),
        issuedAt = getTimestamp("issued_at")?.toInstant(),
    )
}
