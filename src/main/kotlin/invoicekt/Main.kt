package invoicekt

import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.time.Clock
import java.time.Duration

fun main() {
    val url = System.getenv("DATABASE_URL") ?: "jdbc:postgresql://localhost:5432/invoices"
    val user = System.getenv("DB_USER") ?: "invoices"
    val password = System.getenv("DB_PASSWORD") ?: "invoices"
    val port = System.getenv("PORT")?.toInt() ?: 8080
    val sweepMinutes = System.getenv("OVERDUE_SWEEP_MINUTES")?.toLong() ?: 5L

    val db = Db.connect(url, user, password)
    Db.migrate(db.dataSource)
    val clock = Clock.systemUTC()
    val deps = Deps(db, InvoiceService(db, clock), IdempotentExecutor(db, clock))

    val background = CoroutineScope(SupervisorJob())
    val sweeper = OverdueSweeper(db, clock)
    Periodic.launch(background, Duration.ofMinutes(sweepMinutes), "overdue sweep") { sweeper.sweep() }

    Runtime.getRuntime().addShutdownHook(Thread { background.cancel() })
    embeddedServer(Netty, port = port) { module(deps) }.start(wait = true)
}
