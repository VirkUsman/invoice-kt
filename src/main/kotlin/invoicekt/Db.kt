package invoicekt

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.flywaydb.core.Flyway
import java.sql.Connection
import javax.sql.DataSource

class Db(val dataSource: DataSource) {
    /**
     * Runs `block` in one transaction on the IO dispatcher. JDBC blocks, so it never runs on the
     * Ktor event loop. Any exception rolls back.
     */
    suspend fun <T> tx(block: (Connection) -> T): T = withContext(Dispatchers.IO) {
        dataSource.connection.use { c ->
            c.autoCommit = false
            try {
                block(c).also { c.commit() }
            } catch (e: Throwable) {
                runCatching { c.rollback() }
                throw e
            }
        }
    }

    companion object {
        fun connect(url: String, user: String, password: String, maxPool: Int = 10): Db {
            val cfg = HikariConfig().apply {
                jdbcUrl = url
                username = user
                this.password = password
                maximumPoolSize = maxPool
                poolName = "invoice-kt"
            }
            return Db(HikariDataSource(cfg))
        }

        fun migrate(dataSource: DataSource) {
            Flyway.configure().dataSource(dataSource).load().migrate()
        }
    }
}
