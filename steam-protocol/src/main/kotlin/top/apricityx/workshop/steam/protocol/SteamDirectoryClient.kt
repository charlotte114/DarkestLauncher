package top.apricityx.workshop.steam.protocol

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

class SteamDirectoryClient(
    private val client: OkHttpClient = newDefaultOkHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val apiBaseUrl: HttpUrl = "https://api.steampowered.com/".toHttpUrl(),
) {
    companion object {
        /**
         * CM 节点目录内存缓存。loadServers 原来每个会话都重新拉一遍，而
         * api.steampowered.com 在部分网络下挑 IP（几个 TLS 握手黑洞），冷启动能卡几十秒。
         * 缓存 + 启动预热让进工坊的第一次搜索直接拿到节点列表。TTL 10 分钟，过期重新拉。
         */
        private data class Directory(
            val url: HttpUrl,
            val servers: List<CmServer>?,
            val atNanos: Long = System.nanoTime(),
        ) {
            fun fresh(ttlMs: Long) = (System.nanoTime() - atNanos) / 1_000_000L < ttlMs
        }

        @Volatile private var directory: Directory? = null
        private val cacheMutex = Mutex()
        private const val CACHE_TTL_MS = 10 * 60 * 1000L
        private const val FAILURE_BACKOFF_MS = 3_000L

        fun cachedServers(maxAgeMs: Long = CACHE_TTL_MS): List<CmServer>? =
            directory?.takeIf { it.fresh(maxAgeMs) }?.servers
    }

    suspend fun loadServers(cellId: UInt = 0u, maxCount: UInt = 50u): List<CmServer> = withContext(Dispatchers.IO) {
        val url = apiBaseUrl.newBuilder()
            .addPathSegments("ISteamDirectory/GetCMListForConnect/v1/")
            .addQueryParameter("format", "json")
            .addQueryParameter("cellid", cellId.toString())
            .addQueryParameter("maxcount", maxCount.toString())
            .build()
        cacheMutex.withLock {
            // 预热、搜索和下载只共用相同目录。失败时排队的请求也不要逐个重试。
            directory?.takeIf { it.url == url }?.let { cached ->
                if (cached.servers != null && cached.fresh(CACHE_TTL_MS)) return@withLock cached.servers
                if (cached.servers == null && cached.fresh(FAILURE_BACKOFF_MS)) {
                    throw SteamProtocolException("Steam directory temporarily unavailable")
                }
            }
            try {
                val servers = fetchServers(Request.Builder().url(url).build())
                if (servers.isEmpty()) throw SteamProtocolException("Steam directory returned no CM servers")
                directory = Directory(url, servers)
                servers
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                directory = Directory(url, null)
                throw failure
            }
        }
    }

    private suspend fun fetchServers(request: Request): List<CmServer> =
        client.readCancellable(request) { response ->
            if (!response.isSuccessful) {
                throw SteamProtocolException("Steam directory request failed: ${response.code}")
            }
            val parsed = json.decodeFromString<CmDirectoryEnvelope>(response.body.string())
            // The closest region can be completely unreachable on the user's
            // network. Interleave regions so the bounded connection race does
            // not fill all its slots with ports on the same blocked hosts.
            val byRegion = parsed.response.serverList
                .filter { it.type == "websockets" }
                .distinctBy { it.endpoint }
                .groupBy { it.dc.ifBlank { it.endpoint.substringBefore(':') } }
                .values.map { it.iterator() }
            buildList {
                while (byRegion.any { it.hasNext() }) {
                    byRegion.forEach { region ->
                        if (region.hasNext()) {
                            val server = region.next()
                            add(CmServer(endpoint = server.endpoint, type = server.type))
                        }
                    }
                }
            }
        }

    suspend fun loadContentServers(cellId: UInt = 0u, maxCount: UInt = 20u): List<CdnServer> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(
                apiBaseUrl.newBuilder()
                    .addPathSegments("IContentServerDirectoryService/GetServersForSteamPipe/v1/")
                    .addQueryParameter("cell_id", cellId.toString())
                    .addQueryParameter("max_servers", maxCount.toString())
                    .build(),
            )
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw SteamProtocolException("Steam content directory request failed: ${response.code}")
            }
            val payload = response.body?.string().orEmpty()
            val parsed = json.decodeFromString<ContentServerEnvelope>(payload)
            parsed.response.servers.map {
                CdnServer(
                    type = it.type,
                    sourceId = it.sourceId,
                    cellId = it.cellId ?: cellId.toInt(),
                    load = it.load,
                    weightedLoad = it.weightedLoad,
                    numEntriesInClientList = it.numEntriesInClientList,
                    steamChinaOnly = it.steamChinaOnly,
                    host = it.host,
                    vHost = it.vHost,
                    useAsProxy = it.useAsProxy,
                    proxyRequestPathTemplate = it.proxyRequestPathTemplate,
                    httpsSupport = it.httpsSupport,
                    allowedAppIds = it.allowedAppIds.map(Int::toUInt),
                    priorityClass = it.priorityClass.toUInt(),
                )
            }
        }
    }
}

@Serializable
private data class CmDirectoryEnvelope(
    val response: CmDirectoryResponse,
)

@Serializable
private data class CmDirectoryResponse(
    @SerialName("serverlist")
    val serverList: List<CmServerDto>,
)

@Serializable
private data class CmServerDto(
    val endpoint: String,
    val type: String,
    val dc: String = "",
)

@Serializable
private data class ContentServerEnvelope(
    val response: ContentServerResponse,
)

@Serializable
private data class ContentServerResponse(
    val servers: List<CdnServerDto>,
)

@Serializable
private data class CdnServerDto(
    val type: String,
    @SerialName("source_id")
    val sourceId: Int,
    @SerialName("cell_id")
    val cellId: Int? = null,
    val load: Int = 0,
    @SerialName("weighted_load")
    val weightedLoad: Float = 0f,
    @SerialName("num_entries_in_client_list")
    val numEntriesInClientList: Int = 0,
    @SerialName("steam_china_only")
    val steamChinaOnly: Boolean = false,
    val host: String,
    val vhost: String,
    @SerialName("use_as_proxy")
    val useAsProxy: Boolean = false,
    @SerialName("proxy_request_path_template")
    val proxyRequestPathTemplate: String? = null,
    @SerialName("https_support")
    val httpsSupport: String = "",
    @SerialName("allowed_app_ids")
    val allowedAppIds: List<Int> = emptyList(),
    @SerialName("priority_class")
    val priorityClass: Int = 0,
) {
    val vHost: String get() = vhost
}
