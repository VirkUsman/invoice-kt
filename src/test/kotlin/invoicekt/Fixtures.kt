package invoicekt

import org.junit.jupiter.api.BeforeEach
import java.time.Instant
import java.time.LocalDate

fun sampleInvoice(
    due: LocalDate = LocalDate.of(2026, 12, 31),
    lines: List<NewLine> = listOf(
        NewLine("Design work", 10, 8_000, 2_000),
        NewLine("Hosting", 1, 2_500, 0),
    ),
) = NewInvoice("Northwind GmbH", "billing@northwind.example", "EUR", due, lines)

abstract class DbTest {
    protected val clock = MutableClock(Instant.parse("2026-11-01T09:00:00Z"))
    protected val db get() = TestDb.db
    protected val service by lazy { InvoiceService(db, clock) }

    @BeforeEach
    fun clean() = TestDb.reset()
}
