package invoicekt

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PeriodicTest {
    @Test
    fun `runs immediately and then once per interval`() = runTest {
        var runs = 0
        val job = Periodic.launch(backgroundScope, Duration.ofMinutes(5), "t") { runs++ }
        runCurrent()
        assertEquals(1, runs)
        advanceTimeBy(Duration.ofMinutes(5).toMillis())
        runCurrent()
        assertEquals(2, runs)
        advanceTimeBy(Duration.ofMinutes(10).toMillis())
        runCurrent()
        assertEquals(4, runs)
        job.cancel()
    }

    @Test
    fun `a failing run does not stop the loop`() = runTest {
        var runs = 0
        Periodic.launch(backgroundScope, Duration.ofSeconds(1), "t") {
            runs++
            if (runs == 1) error("first run fails")
        }
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()
        assertTrue(runs >= 3)
    }

    @Test
    fun `cancelling stops further runs`() = runTest {
        var runs = 0
        val job = Periodic.launch(backgroundScope, Duration.ofSeconds(1), "t") { runs++ }
        runCurrent()
        job.cancel()
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(1, runs)
    }
}
