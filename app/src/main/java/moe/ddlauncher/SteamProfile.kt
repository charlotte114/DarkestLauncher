package moe.ddlauncher

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Steam 公开资料：头像 + 昵称。
 *
 * 数据源是 `steamcommunity.com/profiles/<steamID64>/?xml=1` 这个公开页：
 * 不需要 API key，也不消耗登录 token，返回的 XML 里直接带 avatarFull / avatarMedium / steamID。
 * 请求复用 [WorkshopRepo.http]（已经挂上 Watt 加速，steamcommunity 和头像 CDN 都在名单里）。
 *
 * 结果缓存在 SharedPreferences 里，24 小时内不重复拉；拉失败就保留旧值，
 * 界面继续用首字母兜底，不弹错、不阻塞。
 */
object SteamProfile {

    data class Info(val steamId: Long, val persona: String, val avatar: String)

    private const val PREF = "steam_profile"
    private const val KEY_ID = "steam_id"
    private const val KEY_NAME = "persona"
    private const val KEY_AVATAR = "avatar"
    private const val KEY_AT = "fetched_at"
    private const val TTL_MS = 24L * 60L * 60L * 1000L

    fun cached(ctx: Context, steamId: Long): Info? {
        if (steamId <= 0L) return null
        val p = ctx.getSharedPreferences(PREF, 0)
        if (p.getLong(KEY_ID, 0L) != steamId) return null
        val avatar = p.getString(KEY_AVATAR, "").orEmpty()
        val persona = p.getString(KEY_NAME, "").orEmpty()
        if (avatar.isBlank() && persona.isBlank()) return null
        return Info(steamId, persona, avatar)
    }

    fun isFresh(ctx: Context, steamId: Long): Boolean {
        val p = ctx.getSharedPreferences(PREF, 0)
        return p.getLong(KEY_ID, 0L) == steamId &&
            System.currentTimeMillis() - p.getLong(KEY_AT, 0L) < TTL_MS
    }

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREF, 0).edit().clear().apply()
    }

    suspend fun fetch(ctx: Context, steamId: Long): Info? = withContext(Dispatchers.IO) {
        if (steamId <= 0L) return@withContext null
        val xml = runCatching {
            val client = WorkshopRepo.http.newBuilder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .callTimeout(25, TimeUnit.SECONDS)
                .build()
            client.newCall(
                Request.Builder()
                    .url("https://steamcommunity.com/profiles/$steamId/?xml=1")
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.6")
                    .get()
                    .build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body?.string()
            }
        }.getOrNull() ?: return@withContext null

        val persona = tag(xml, "steamID").orEmpty()
        val avatar = tag(xml, "avatarFull").orEmpty().ifBlank { tag(xml, "avatarMedium").orEmpty() }
        if (avatar.isBlank() && persona.isBlank()) return@withContext null

        val info = Info(steamId, persona, avatar)
        ctx.getSharedPreferences(PREF, 0).edit()
            .putLong(KEY_ID, steamId)
            .putString(KEY_NAME, persona)
            .putString(KEY_AVATAR, avatar)
            .putLong(KEY_AT, System.currentTimeMillis())
            .apply()
        info
    }

    /** 取 `<tag><![CDATA[value]]></tag>` 或 `<tag>value</tag>` 里的内容 */
    private fun tag(xml: String, name: String): String? {
        val m = Regex(
            "<$name>\\s*(?:<!\\[CDATA\\[)?(.*?)(?:\\]\\]>)?\\s*</$name>",
            RegexOption.DOT_MATCHES_ALL,
        ).find(xml) ?: return null
        return unescape(m.groupValues[1].trim())
    }

    private fun unescape(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
}
