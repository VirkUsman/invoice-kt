package invoicekt

import org.testcontainers.containers.PostgreSQLContainer
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** One Postgres container for the whole test JVM, migrated once and emptied between tests. */
object TestDb {
    private val container = PostgreSQLContainer("postgres:16-alpine").apply { start() }

    val db: Db by lazy {
        val db = Db.connect(container.jdbcUrl, container.username, container.password, maxPool = 20)
        Db.migrate(db.dataSource)
        db
    }

    fun reset() {
        db.dataSource.connection.use { c ->
            c.createStatement().use {
                it.execute("TRUNCATE payments, invoice_lines, invoices, idempotency_keys CASCADE")
                it.execute("ALTER SEQUENCE invoice_number_seq RESTART")
            }
        }
    }

    init {
        Runtime.getRuntime().addShutdownHook(Thread { container.stop() })
    }
}

/** A clock the test can move. */
class MutableClock(var now: Instant) : Clock() {
    override fun getZone() = ZoneOffset.UTC
    override fun withZone(zone: java.time.ZoneId?) = this
    override fun instant(): Instant = now
    fun today(): LocalDate = LocalDate.ofInstant(now, ZoneOffset.UTC)
}
