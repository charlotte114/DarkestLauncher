package moe.ddlauncher

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class WorkshopSearchTest {
    private fun entry(id: Long) = WorkshopCatalog.Entry(
        id, "MOD $id", "", "", 0, 0, emptyList(), 0, "", emptyList()
    )

    @Test fun oldResultCannotOverwriteNewResultsEvenIfBackendIgnoresCancellation() = runBlocking {
        val request = LatestRequest()
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val published = mutableListOf<String>()
        request.submit(this, {
            withContext(NonCancellable) {
                entered.complete(Unit)
                release.await()
                "old"
            }
        }) { published.add(it.getOrThrow()) }
        entered.await()
        request.submit(this, { "new" }) { published.add(it.getOrThrow()) }
        release.complete(Unit)
        coroutineContext[kotlinx.coroutines.Job]!!.children.toList().forEach { it.join() }
        assertEquals(listOf("new"), published)
    }

    @Test fun cancellingSearchDoesNotStartWebFallbackOrPublishError() = runBlocking {
        var web = 0
        val entered = CompletableDeferred<Unit>()
        val job = launch {
            searchWithFallback(5000, {
                entered.complete(Unit)
                awaitCancellation()
            }) { web++; "web" }
        }
        entered.await()
        job.cancelAndJoin()
        assertEquals(0, web)
        val request = LatestRequest()
        var published = false
        request.submit(this, { try { awaitCancellation() } finally { throw IOException("closed") } }) {
            published = true
        }
        yield()
        request.cancel()
        coroutineContext[kotlinx.coroutines.Job]!!.children.toList().forEach { it.join() }
        assertFalse(published)
    }

    @Test fun failureAndTimeoutEachTryWebOnceAndSuccessDoesNot() = runBlocking {
        var attempts = 0
        val web: suspend (Exception) -> String = { attempts++; "web" }
        assertEquals("primary", searchWithFallback(1000, { "primary" }, fallback = web))
        assertEquals(0, attempts)
        assertEquals("web", searchWithFallback(1000, { throw IOException("no route") }, fallback = web))
        assertEquals("web", searchWithFallback(10, { awaitCancellation() }, fallback = web))
        assertEquals(2, attempts)
    }

    @Test fun slowAnonymousSearchKeepsFirstSuccessAndCancelsLoser() = runBlocking {
        val stopped = CompletableDeferred<Unit>()
        val result = searchWithFallback(5_000L, {
            try { awaitCancellation() } finally { stopped.complete(Unit) }
        }, webDelayMs = 10) { "web" }
        assertEquals("web", result)
        assertTrue(stopped.isCompleted)
        val gate = CompletableDeferred<Unit>()
        val main = searchWithFallback(5_000L, { gate.await(); "main" }, webDelayMs = 10) {
            gate.complete(Unit)
            throw IOException("web failed")
        }
        assertEquals("main", main)
    }

    @Test fun duplicateIdsAndEmptyOrRepeatedPagesDoNotStartInfiniteRequests() {
        val first = AppViewModel.WorkshopState().pageReceived(1, listOf(entry(1), entry(1), entry(2)), 100)
        assertEquals(listOf(1L, 2L), first.results.map { it.id })
        assertTrue(first.hasNextPage)
        val next = first.pageReceived(2, listOf(entry(2), entry(3)), 100)
        assertEquals(listOf(1L, 2L, 3L), next.results.map { it.id })
        assertFalse(next.pageReceived(3, emptyList(), 100).hasNextPage)
        assertFalse(next.pageReceived(3, listOf(entry(3)), 100).hasNextPage)
        assertEquals(listOf(entry(4)), next.pageReceived(1, listOf(entry(4)), 1).results)
        assertFalse(next.pageReceived(1, emptyList(), 100).hasNextPage)
    }

    @Test fun typingNewQueryDoesNotLockSubmitAndFailureKeepsCommittedPage() {
        val loading = AppViewModel.WorkshopState(query = "one", queryDraft = "two", loadingList = true)
        assertFalse(loading.submittingSameQuery)
        assertTrue(loading.copy(queryDraft = "one ").submittingSameQuery)
        val first = loading.pageReceived(1, listOf(entry(1)), 2)
        val failed = first.copy(pageFailed = true)
        assertTrue(failed.hasNextPage)
        assertEquals(1, failed.onlinePage)
        val retry = failed.pageReceived(failed.onlinePage + 1, listOf(entry(2)), 2)
        assertEquals(2, retry.onlinePage)
        assertFalse(retry.pageFailed)
        assertFalse(retry.hasNextPage)
    }
}
