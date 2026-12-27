package moe.ddlauncher

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 同一界面只有最新一次请求能更新列表。提交、取消和发布结果都在主线程。 */
internal class LatestRequest {
    private var job: Job? = null

    fun cancel() {
        job?.cancel()
        job = null
    }

    fun <T> submit(scope: CoroutineScope, request: suspend () -> T, publish: (Result<T>) -> Unit) {
        cancel()
        val next = scope.launch(start = CoroutineStart.LAZY) {
            val result = runCatching { request() }
            // 某些网络库在取消后仍返回数据或 IOException，两者都不能覆盖后来的搜索。
            ensureActive()
            publish(result)
        }
        job = next
        next.start()
    }
}

/** 主通道及时返回时仅发一次请求。匿名查询遇到慢连接时，网页可提前开始，任一路成功就取消另一路。 */
internal suspend fun <T : Any> searchWithFallback(
    primaryMs: Long,
    primary: suspend () -> T,
    webDelayMs: Long = primaryMs,
    fallback: suspend (Exception) -> T,
): T = coroutineScope {
    suspend fun attempt(load: suspend () -> T): Result<T> = try {
        Result.success(load())
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        Result.failure(e)
    }

    val main = async { attempt { withTimeout(primaryMs) { primary() } } }
    val early = withTimeoutOrNull(webDelayMs) { main.await() }
    ensureActive()
    if (early != null) {
        early.getOrNull()?.let { return@coroutineScope it }
        return@coroutineScope fallback(early.exceptionOrNull() as Exception)
    }
    val web = async { attempt { fallback(java.net.SocketTimeoutException("工坊主通道响应慢")) } }
    try {
        val (first, other) = select {
            main.onAwait { it to web }
            web.onAwait { it to main }
        }
        first.getOrNull() ?: other.await().getOrThrow()
    } finally {
        main.cancel()
        web.cancel()
    }
}

internal fun AppViewModel.WorkshopState.pageReceived(
    page: Int,
    entries: List<WorkshopCatalog.Entry>,
    total: Int,
    nextPage: Boolean? = null,
): AppViewModel.WorkshopState {
    val previous = if (page == 1) emptyList() else results
    val merged = (previous + entries).distinctBy { it.id }
    // 后备服务有时返回重复页或空页，即使报告的总数很大也不要继续自动请求。
    val exhausted = merged.size == previous.size || nextPage == false
    return copy(
        loadingList = false, onlineLoadingMore = false, pageFailed = false,
        onlineSource = true, onlinePage = page,
        onlineTotal = if (exhausted) merged.size else maxOf(total, merged.size),
        estimatedTotal = nextPage != null,
        results = merged, collectionEntries = merged, visible = merged.size.coerceAtLeast(36),
        error = if (merged.isEmpty()) "没有匹配的 MOD" else null,
    )
}
