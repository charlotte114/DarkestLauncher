package moe.ddlauncher

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import top.apricityx.workshop.steam.protocol.readCancellable
import java.util.concurrent.TimeUnit

/**
 * 匿名浏览 Steam 创意工坊——照搬 Apricityx/WorkshopAndroidDownloader 的做法：
 *
 * 不登录、不填 API Key，直接 GET steamcommunity.com/workshop/browse/ 这个公开网页，
 * 从 HTML 里解析出条目（id / 标题 / 作者 / 预览图 / 简介）。文件大小再用公开的
 * ISteamRemoteStorage/GetPublishedFileDetails 补一次（这个接口本来就不需要登录）。
 *
 * Steam 现在新版页面有两种形态：老的是 <div class="workshopItem"> 列表，新的是
 * SSR（<script id="valve-ssr-data"> 里的 JSON）。两种都解析，优先老版。
 */
object WorkshopBrowseRepo {

    private const val BASE = "https://steamcommunity.com/"
    private const val DETAILS = "https://api.steampowered.com/ISteamRemoteStorage/GetPublishedFileDetails/v1/"

    // 和上游 STEAM_WEB_BROWSER_USER_AGENT 一字不差：Steam 会按 UA 区分页面形态，
    // 老 UA 容易被边缘节点当成爬虫直接 403。
    private const val UA = "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private const val ACCEPT =
        "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8"

    /**
     * 网页抓取专用客户端，参数照搬上游 `createWorkshopBrowseDetailClient()`：
     * 5/8/8/8 秒短超时 + 强制 HTTP/1.1 + **禁用连接复用**。
     *
     * 最后一点是关键：国内网络里一条被中间设备悄悄掐死的 keep-alive 连接会被 OkHttp
     * 继续拿去复用，表现就是「第一次能打开、刷新一下就一直 timeout」。每次新建连接反而稳。
     */
    private val client: OkHttpClient by lazy {
        WattAccelerator.decorate(
            OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .writeTimeout(8, TimeUnit.SECONDS)
                .callTimeout(8, TimeUnit.SECONDS)
                .protocols(listOf(Protocol.HTTP_1_1))
                .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
                .retryOnConnectionFailure(true)
                .followRedirects(true)
                .followSslRedirects(true)
        ).build()
    }

    /** 网页里 browsesort / actualsort 的值，对应启动器的四种排序 */
    private fun sortValues(sort: WorkshopCatalog.Sort): Pair<String, String> = when (sort) {
        WorkshopCatalog.Sort.Popular -> "trend" to "trend"
        WorkshopCatalog.Sort.Recent -> "mostrecent" to "mostrecent"
        WorkshopCatalog.Sort.Updated -> "lastupdated" to "lastupdated"
        WorkshopCatalog.Sort.Subscribed -> "totaluniquesubscribers" to "totaluniquesubscribers"
    }

    suspend fun search(
        text: String,
        page: Int,
        sort: WorkshopCatalog.Sort,
        days: Int,
        http: OkHttpClient = client,
    ): WorkshopRepo.SubscriptionPage = withContext(Dispatchers.IO) {
        val (browseSort, actualSort) = sortValues(sort)
        val url = BASE.toHttpUrl().newBuilder()
            .addPathSegments("workshop/browse/")
            .addQueryParameter("appid", WorkshopRepo.APP_ID.toString())
            .addQueryParameter("searchtext", text)
            .addQueryParameter("childpublishedfileid", "0")
            .addQueryParameter("l", "schinese")
            .addQueryParameter("browsesort", browseSort)
            .addQueryParameter("section", "readytouseitems")
            .addQueryParameter("actualsort", actualSort)
            .addQueryParameter("p", page.toString())
            .addQueryParameter("numperpage", WorkshopRepo.PAGE_SIZE.toString())
            .apply {
                val window = WorkshopRepo.searchDays(text, sort, days)
                if (window > 0) addQueryParameter("days", window.toString())
            }
            .build()

        val request = Request.Builder().url(url)
            .header("User-Agent", UA)
            .header("Accept", ACCEPT)
            .build()

        // 1) 从 HTML 解析条目
        val payload = loadHtml(http, request)
        var parsed = parseLegacy(payload, page)
        if (parsed.items.isEmpty()) parsed = parseSsr(payload, page)
        if (parsed.items.isEmpty() && !parsed.recognizedEmpty) {
            throw IllegalStateException("工坊网页能打开，但没解析出条目（Steam 页面结构可能变了）")
        }

        // 2) 用公开 Web API 补文件大小 / 订阅数 / 更新时间（一次批量）
        currentCoroutineContext().ensureActive()
        val unique = parsed.items.distinctBy { it.id }
        val enriched = withTimeoutOrNull(4_000L) { enrichWithDetails(unique, http) }
            ?: unique.map { it.toItem() }
        WorkshopRepo.searchPage(page, enriched, parsed.total, hasNext = parsed.hasNext)
    }

    internal suspend fun loadHtml(client: OkHttpClient, request: Request): String {
        var lastError: Exception? = null
        repeat(2) {
            try {
                return client.readCancellable(request) { resp ->
                    check(resp.isSuccessful) { "工坊网页返回 ${resp.code}" }
                    val body = resp.body?.string().orEmpty()
                    check(body.length >= 200) { "工坊网页返回空内容" }
                    body
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                lastError = failure
            }
        }
        throw IllegalStateException(
            "连不上 steamcommunity.com：${lastError?.message ?: "未知错误"}（可能需要代理）", lastError,
        )
    }

    private data class RawItem(
        val id: Long,
        val title: String,
        val preview: String,
        val author: String,
        val description: String,
    )

    private data class Parsed(val items: List<RawItem>, val total: Int, val hasNext: Boolean, val recognizedEmpty: Boolean = false)

    // ---------- 老版页面：<div class="workshopItem"> ----------
    private val itemBlockRegex = Regex(
        """<div\b[^>]*class="workshopItem"[^>]*>(.*?<div class="workshopItemAuthorName ellipsis">.*?</div>.*?)</div>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val itemHeaderRegex = Regex(
        """<a\b[^>]*href="[^"]*?id=(\d+)[^"]*"[^>]*class="ugc"[^>]*data-appid="(\d+)"[^>]*data-publishedfileid="\d+"[^>]*>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val itemPreviewRegex = Regex(
        """class="workshopItemPreviewImage[^"]*"\s+src="([^"]+)"""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val itemTitleRegex = Regex(
        """class="workshopItemTitle ellipsis">(.*?)</div>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val itemAuthorRegex = Regex(
        """class="workshopItemAuthorName ellipsis">.*?<a\b[^>]*>(.*?)</a>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )

    private fun parseLegacy(payload: String, page: Int): Parsed {
        val items = itemBlockRegex.findAll(payload).mapNotNull { block ->
            val b = block.groupValues[1]
            val header = itemHeaderRegex.find(b) ?: return@mapNotNull null
            val id = header.groupValues[1].toLongOrNull() ?: return@mapNotNull null
            RawItem(
                id = id,
                title = strip(itemTitleRegex.find(b)?.groupValues?.getOrNull(1).orEmpty()),
                preview = itemPreviewRegex.find(b)?.groupValues?.getOrNull(1).orEmpty(),
                author = strip(itemAuthorRegex.find(b)?.groupValues?.getOrNull(1).orEmpty()),
                description = "",
            )
        }.toList()
        // 和上游一致：出现「下一页」按钮就认为还有
        val hasNext = items.isNotEmpty() && Regex("""(?:&(?:amp;)?|\?)p=${page + 1}\b""").containsMatchIn(payload) &&
            (payload.contains("class='pagebtn'") || payload.contains("class=\"pagebtn\""))
        return Parsed(items, 0, hasNext)
    }

    // ---------- 新版 SSR：<script id="valve-ssr-data"> ----------
    private val ssrDataScriptRegex = Regex(
        """<script\b[^>]*id="valve-ssr-data"[^>]*>(.*?)</script>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )

    private fun parseSsr(payload: String, page: Int): Parsed {
        // 两种 embedding：新的是 <script id="valve-ssr-data">{...}</script>；
        // 老的是 window.SSR.renderContext = JSON.parse("...") （字符串里带转义）
        var script = ssrDataScriptRegex.find(payload)?.groupValues?.getOrNull(1)
        if (script.isNullOrBlank()) {
            script = legacySsrRenderContext(payload)
        }
        if (script.isNullOrBlank()) return Parsed(emptyList(), 0, false)
        // 不引 kotlinx-serialization：用 org.json 从 SSR 的 queryData 里捞 results
        try {
            val root = org.json.JSONObject(script)
            val ctx = root.optJSONObject("renderContext") ?: root
            val queryData = ctx.optString("queryData", "")
            if (queryData.isBlank()) return Parsed(emptyList(), 0, false)
            val q = org.json.JSONObject(queryData)
            val queries = q.optJSONArray("queries") ?: return Parsed(emptyList(), 0, false)
            // 作者名表：PlayerLinkDetails -> steamId -> persona_name
            val names = HashMap<String, String>()
            for (i in 0 until queries.length()) {
                val entry = queries.optJSONObject(i) ?: continue
                val key = entry.optJSONArray("queryKey") ?: continue
                if (key.optString(0, "") != "PlayerLinkDetails") continue
                val sid = key.optString(1, "")
                val name = entry.optJSONObject("state")
                    ?.optJSONObject("data")
                    ?.optJSONObject("public_data")
                    ?.optString("persona_name", "").orEmpty()
                if (sid.isNotBlank() && name.isNotBlank()) names[sid] = name
            }
            var results: org.json.JSONArray? = null
            var totalPages = page
            var total = 0
            for (i in 0 until queries.length()) {
                val data = queries.optJSONObject(i)
                    ?.optJSONObject("state")?.optJSONObject("data") ?: continue
                val r = data.optJSONArray("results")
                if (r != null && data.has("current_page")) {
                    results = r
                    totalPages = data.optInt("total_pages", page)
                    total = data.optInt("total_count", data.optInt("total", data.optInt("total_results", 0)))
                    break
                }
            }
            if (results == null) return Parsed(emptyList(), 0, false)
            val items = (0 until results.length()).mapNotNull { i ->
                val o = results.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("publishedfileid", "").toLongOrNull() ?: return@mapNotNull null
                val sid = o.optString("creator", "")
                RawItem(
                    id = id,
                    title = strip(o.optString("title", "")),
                    preview = o.optString("preview_url", ""),
                    author = names[sid].orEmpty(),
                    description = strip(o.optString("short_description", "")),
                )
            }.toList()
            return Parsed(items, total, page < totalPages || page * WorkshopRepo.PAGE_SIZE < total,
                recognizedEmpty = results.length() == 0)
        } catch (t: Throwable) {
            return Parsed(emptyList(), 0, false)
        }
    }

    /**
     * 从 window.SSR.renderContext = JSON.parse("...."); 里抠出那个带转义的 JSON 字符串，
     * 处理好嵌套的转义引号（不能简单找第一个 " 就截断）。
     */
    private fun legacySsrRenderContext(payload: String): String? {
        val marker = Regex("""window\.SSR\.renderContext\s*=\s*JSON\.parse\(""")
        val m = marker.find(payload) ?: return null
        val start = m.range.last + 1
        var i = start
        while (i < payload.length) {
            if (payload[i] == '"') {
                var slashes = 0
                var p = i - 1
                while (p >= start && payload[p] == '\\') { slashes++; p-- }
                if (slashes % 2 == 0 && payload.getOrNull(i + 1) == ')' && payload.getOrNull(i + 2) == ';') {
                    // 截出来的还是 JS 字符串字面量（带 \uXXXX 和 \"），转成真正的 JSON 文本
                    val literal = payload.substring(start, i)
                    return try {
                        org.json.JSONObject("{\"v\":\"$literal\"}").getString("v")
                    } catch (t: Throwable) {
                        literal.replace("\\\"", "\"").replace("\\\\", "\\")
                    }
                }
            }
            i++
        }
        return null
    }

    // ---------- 用公开 Web API 补元数据 ----------
    private suspend fun enrichWithDetails(raw: List<RawItem>, http: OkHttpClient): List<WorkshopRepo.Item> {
        if (raw.isEmpty()) return emptyList()
        val byId = raw.associateBy { it.id }

        val body = okhttp3.FormBody.Builder()
            .add("itemcount", raw.size.toString())
            .add("appid", WorkshopRepo.APP_ID.toString())
            .apply { raw.forEachIndexed { i, it -> add("publishedfileids[$i]", it.id.toString()) } }
            .build()
        val request = Request.Builder().url(DETAILS).post(body).build()
        return try {
            http.readCancellable(request) { resp ->
                if (!resp.isSuccessful) return@readCancellable raw.map { it.toItem() }
                val arr = org.json.JSONObject(resp.body?.string().orEmpty())
                    .optJSONObject("response")?.optJSONArray("publishedfiledetails")
                    ?: return@readCancellable raw.map { it.toItem() }
                val out = HashMap<Long, WorkshopRepo.Item>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (o.optInt("result", 1) != 1) continue
                    val id = o.optString("publishedfileid", "").toLongOrNull() ?: continue
                    val base = byId[id] ?: continue
                    out[id] = base.toItem().copy(
                        title = o.optString("title", "").ifBlank { base.title },
                        sizeBytes = o.optString("file_size", "0").toLongOrNull() ?: 0L,
                        updated = o.optString("time_updated", "0").toLongOrNull() ?: 0L,
                        subscriptions = o.optString("subscriptions", "0").toLongOrNull() ?: 0L,
                        previewUrl = o.optString("preview_url", "").ifBlank { base.preview },
                        description = strip(o.optString("short_description", "").ifBlank { base.description }),
                    )
                }
                // 批量接口可能乱序或缺项，仍以网页的排序与条目为准。
                raw.map { out[it.id] ?: it.toItem() }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            raw.map { it.toItem() }
        }
    }

    private fun RawItem.toItem(): WorkshopRepo.Item =
        WorkshopRepo.Item(
            id = id,
            title = title,
            sizeBytes = 0L,
            updated = 0L,
            subscriptions = 0L,
            previewUrl = preview,
            description = description,
            creator = author,
            tags = emptyList(),
        )

    private fun strip(s: String): String {
        if (s.isBlank()) return ""
        return s.replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\[/?[A-Za-z][A-Za-z0-9_]*(?:=[^]]+)?\\]"), " ")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"")
            .replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
            .replace(Regex("&#x?[0-9A-Fa-f]+;"), " ")
            .replace(Regex("\\s+"), " ").trim()
    }
}
