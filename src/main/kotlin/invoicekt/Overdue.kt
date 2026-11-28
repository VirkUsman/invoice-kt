package invoicekt

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.sql.Date
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset

class OverdueSweeper(private val db: Db, private val clock: Clock = Clock.systemUTC()) {

    /** Marks issued and partially paid invoices whose due date has passed. Returns how many changed. */
    suspend fun sweep(): Int = db.tx { c ->
        val today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC)
        c.prepareStatement(
            "UPDATE invoices SET status = 'OVERDUE' WHERE status IN ('ISSUED', 'PARTIALLY_PAID') AND due_date < ?",
        ).use { ps ->
            ps.setDate(1, Date.valueOf(today))
            ps.executeUpdate()
        }
    }
}

/** Runs `action` now and then every `interval`. A failing run is logged and the loop carries on. */
object Periodic {
    private val log = LoggerFactory.getLogger(Periodic::class.java)

    fun launch(scope: CoroutineScope, interval: Duration, name: String, action: suspend () -> Unit): Job =
        scope.launch {
            while (isActive) {
                try {
                    action()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.warn("{} failed, will retry in {}", name, interval, e)
                }
                delay(interval.toMillis())
            }
        }
}
