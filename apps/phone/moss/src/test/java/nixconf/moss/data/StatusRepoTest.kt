package nixconf.moss.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import nixconf.core.fleet.BatteryState
import nixconf.moss.model.Fx
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StatusRepoTest {
    private var clock = 0L
    private var routesCalls = 0
    private var routesResult: nixconf.core.fleet.RoutesAnswer? = Fx.routes()

    private fun repo(slow: Long = 0) = StatusRepo(
        routes = { routesCalls++; if (slow > 0) delay(slow); routesResult },
        battery = { if (slow > 0) delay(slow); BatteryState(true, 100) },
        sync = { false },
        models = { true },
        vpn = { true },
        now = { clock },
    )

    @Test
    fun refreshAtMostEveryThirtySeconds() = runTest {
        val r = repo()
        r.refresh()
        clock = 29_999
        r.refresh()
        assertEquals(1, routesCalls)
        r.refresh(force = true)
        assertEquals(2, routesCalls)
        clock = 29_999 + 30_000
        r.refresh()
        assertEquals(3, routesCalls)
    }

    @Test
    fun failedFetchKeepsTheLastValue() = runTest {
        val r = repo()
        r.refresh()
        val first = r.snapshot.value.routes
        routesResult = null
        clock = 60_000
        r.refresh()
        assertEquals(first, r.snapshot.value.routes)
        assertEquals(0L, r.snapshot.value.routes!!.at)
        assertEquals(60_000L, r.snapshot.value.now)
    }

    @Test
    fun fetchesRunInParallel() = runTest {
        val r = repo(slow = 1_000)
        r.refresh()
        assertTrue("took ${currentTime} ms", currentTime < 1_500)
    }

    @Test
    fun startsEmpty() {
        val s = repo().snapshot.value
        assertNull(s.routes)
        assertNull(s.vpnUp)
    }

    @Test
    fun syncthingCompletion() {
        assertEquals(true, parseSyncBehind("""{"completion": 97.5, "needBytes": 10}"""))
        assertEquals(false, parseSyncBehind("""{"completion": 100}"""))
        assertNull(parseSyncBehind("nope"))
    }

    @Test
    fun llamaRunningModels() {
        val resident = """{"running": [{"model": "qwen3-embedding:0.6b", "state": "ready"}, {"model": "qwen3.5:4b", "state": "ready"}]}"""
        assertEquals(false, parseModelsLoaded(resident))
        val chat = """{"running": [{"model": "qwen3.5:4b", "state": "ready"}, {"model": "qwen3.6:35b-a3b", "state": "ready"}]}"""
        assertEquals(true, parseModelsLoaded(chat))
        assertNull(parseModelsLoaded("{}"))
    }

    @Test
    fun f3_tailnetOffSkipsTheTailnetFetches() = runTest {
        var vpnOn = false
        var tailnetCalls = 0
        val r = StatusRepo(
            routes = { tailnetCalls++; Fx.routes() },
            battery = { tailnetCalls++; null },
            sync = { false },
            models = { tailnetCalls++; true },
            vpn = { vpnOn },
            now = { clock },
        )
        r.refresh()
        assertEquals(0, tailnetCalls)
        assertEquals(false, r.snapshot.value.vpnUp)
        assertEquals(false, r.snapshot.value.fresh(r.snapshot.value.syncBehind))
    }

    @Test
    fun f4_failedRoutesAttemptIsRecorded() = runTest {
        routesResult = null
        val r = repo()
        r.refresh()
        assertEquals(0L, r.snapshot.value.routesFailedAt)
        routesResult = Fx.routes()
        clock = 60_000
        r.refresh()
        assertNull(r.snapshot.value.routesFailedAt)
    }
}
