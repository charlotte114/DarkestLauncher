package moe.ddlauncher

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.apricityx.workshop.steam.protocol.SteamDirectoryClient
import top.apricityx.workshop.steam.protocol.SteamProtocolException
import top.apricityx.workshop.steam.protocol.executeForwarded
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class WorkshopNetworkTest {
    private val request = Request.Builder().url("https://workshop.invalid/").build()
    private val directory = """{"response":{"serverlist":[{"endpoint":"cm.invalid:443","type":"websockets"}]}}"""

    private fun Interceptor.Chain.reply(body: String, status: Int = 200): Response =
        Response.Builder().request(request()).protocol(Protocol.HTTP_1_1)
            .code(status).message("test").body(body.toResponseBody()).build()

    @Test fun publicSearchParsesResultsAndRetainsOrderIfEnrichmentFails() = runBlocking {
        fun item(id: Long) = """<div class="workshopItem">
            <a href="?id=$id" class="ugc" data-appid="262060" data-publishedfileid="$id"></a>
            <div class="workshopItemTitle ellipsis">英雄 &amp; $id</div>
            <div class="workshopItemAuthorName ellipsis"><a href="#">author</a></div></div>"""
        val calls = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            if (chain.request().method == "GET") {
                assertEquals("英雄", chain.request().url.queryParameter("searchtext"))
                assertEquals("1", chain.request().url.queryParameter("p"))
                assertNull(chain.request().url.queryParameter("days"))
                chain.reply(item(22222) + item(11111) + item(22222) + """<a class="pagebtn" href="?p=2">Next</a>""")
            } else chain.reply("", 503)
        }.build()
        val result = WorkshopBrowseRepo.search("英雄", 1, WorkshopCatalog.Sort.Popular, 7, http)
        assertEquals(2, calls.get())
        assertEquals(listOf("英雄 & 22222", "英雄 & 11111"), result.items.map { it.title })
        assertEquals(true, result.nextPage)
    }

    @Test fun warmupAndSearchShareDirectoryButOtherParametersDoNot() = runBlocking {
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            chain.reply(directory)
        }.build()
        val base = "https://directory.invalid/".toHttpUrl()
        val results = List(8) {
            async { SteamDirectoryClient(client, apiBaseUrl = base).loadServers().single().endpoint }
        }.awaitAll()
        assertEquals(List(8) { "cm.invalid:443" }, results)
        assertEquals(1, calls.get())
        SteamDirectoryClient(client, apiBaseUrl = base).loadServers(cellId = 2u)
        SteamDirectoryClient(client, apiBaseUrl = base).loadServers(cellId = 2u, maxCount = 10u)
        assertEquals(3, calls.get())
    }

    @Test fun failedAndEmptyDirectoriesBackOffInsteadOfQueuingRetries() = runBlocking {
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val n = calls.incrementAndGet()
            chain.reply("""{"response":{"serverlist":[]}}""", if (n == 1) 503 else 200)
        }.build()
        val cm = SteamDirectoryClient(client, apiBaseUrl = "https://failure.invalid/".toHttpUrl())
        for (cell in listOf(1u, 2u)) {
            repeat(3) {
                val failure = runCatching { cm.loadServers(cell) }.exceptionOrNull()
                assertTrue(failure is SteamProtocolException)
            }
        }
        assertEquals(2, calls.get())
    }

    @Test fun cancelledDirectoryReleasesTheLockAndDoesNotBackOff() = runBlocking {
        val entered = CompletableDeferred<Call>()
        val release = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            if (entered.complete(chain.call())) release.await(5, TimeUnit.SECONDS)
            chain.reply(directory)
        }.build()
        val cm = SteamDirectoryClient(client, apiBaseUrl = "https://cancel.invalid/".toHttpUrl())
        val job = launch { cm.loadServers() }
        try {
            val call = withTimeout(5_000) { entered.await() }
            job.cancelAndJoin()
            assertTrue(call.isCanceled())
            assertEquals("cm.invalid:443", withTimeout(5_000) { cm.loadServers().single().endpoint })
        } finally {
            release.countDown()
        }
    }

    @Test fun wattRefreshIsSharedAndKeepsLastSuccessDuringBackoff() = runBlocking {
        var now = 0L
        val calls = AtomicInteger()
        val config = WattConfigCache(ttlMs = 100, retryMs = 5, nowMs = { now }) {
            when (calls.incrementAndGet()) {
                2 -> "route A"
                4 -> "route B"
                else -> null
            }
        }
        assertNull(config.get())
        assertNull(config.get())
        now = 5
        val warm = List(8) { async(Dispatchers.IO) { config.get() } }.awaitAll()
        assertEquals(List(8) { "route A" }, warm)
        assertEquals(2, calls.get())
        now = 105
        assertEquals("route A", config.get())
        now = 109
        assertEquals("route A", config.get())
        now = 110
        assertEquals("route B", config.get())
        assertEquals(4, calls.get())
    }

    @Test fun successfulBrowseStopsRetryingImmediately() = runBlocking {
        val body = "a".repeat(200)
        for (failures in 0..1) {
            val calls = AtomicInteger()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                chain.reply(body, if (calls.getAndIncrement() < failures) 503 else 200)
            }.build()
            assertEquals(body, WorkshopBrowseRepo.loadHtml(client, request))
            assertEquals(failures + 1, calls.get())
        }
    }

    @Test fun cancellingBrowseAlsoCancelsTheForwardedCallWithoutRetry() = runBlocking {
        val calls = AtomicInteger()
        val started = CompletableDeferred<Call>()
        val release = CountDownLatch(1)
        val forwarder = OkHttpClient.Builder().addInterceptor { chain ->
            started.complete(chain.call())
            release.await(5, TimeUnit.SECONDS)
            throw IOException("test")
        }.build()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            forwarder.newCall(chain.request()).executeForwarded(chain.call())
        }.build()
        val job = launch { WorkshopBrowseRepo.loadHtml(client, request) }
        try {
            val child = withTimeout(5_000) { started.await() }
            job.cancelAndJoin()
            assertTrue(child.isCanceled())
            assertEquals(1, calls.get())
        } finally {
            release.countDown()
        }
    }

    @Test fun pagingKeepsFirstOccurrenceAndUsesServerTotalWhenPresent() {
        val a = WorkshopRepo.Item(1, "a", 0, 0, 0, "", "", "")
        val b = a.copy(id = 2, title = "b")
        val items = listOf(b, a, b.copy(title = "duplicate"))
        val result = WorkshopRepo.searchPage(2, items, total = 200)
        assertEquals(listOf(b, a), result.items)
        assertEquals(200, result.total)
        assertEquals(32, WorkshopRepo.searchPage(2, items, total = 0, hasNext = false).total)
        assertEquals(33, WorkshopRepo.searchPage(2, items, total = 0, hasNext = true).total)
        assertEquals(7, WorkshopRepo.searchDays("", WorkshopCatalog.Sort.Popular, 7))
        assertEquals(0, WorkshopRepo.searchDays("text", WorkshopCatalog.Sort.Popular, 7))
        assertEquals(0, WorkshopRepo.searchDays("", WorkshopCatalog.Sort.Updated, 7))
    }
}
