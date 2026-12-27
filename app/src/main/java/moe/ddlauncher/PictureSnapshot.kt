package moe.ddlauncher

import android.content.Context
import java.io.File

/** 只记本进程完成过的配置。复用前由 WidePatch 重新校验磁盘上的每个文件。 */
internal object PictureSnapshot {
    private data class Key(val root: String, val geometry: String, val profile: String,
                           val layer: String, val known: Set<String>, val patch: String)
    private var verified: Key? = null
    private var screenKey: String? = null

    @Synchronized
    fun matches(root: File, patch: ByteArray, geometry: WideGeometry, known: Set<String>,
                limit: Int, profile: String?, layer: String?): Boolean {
        if (limit != TextureReadLimit.STOCK || verified == null) return false
        return verified == Key(root.canonicalPath, geometry.profile(), profile.orEmpty(), layer.orEmpty(),
            known, GeometryKey.digest(patch))
    }

    @Synchronized
    fun writeFinished(root: File, geometry: WideGeometry?, limit: Int, profile: String?, layer: String?,
                      known: Set<String>, patch: ByteArray?) {
        verified = if (geometry != null && patch != null && limit == TextureReadLimit.STOCK) {
            Key(root.canonicalPath, geometry.profile(), profile.orEmpty(), layer.orEmpty(), HashSet(known),
                GeometryKey.digest(patch))
        } else null
    }

    @Synchronized
    fun invalidateForScreen(ctx: Context) {
        val apk = File(ctx.applicationInfo.sourceDir)
        val key = ctx.packageName + ":" + apk.lastModified() + ":" + apk.length()
        if (key != screenKey) {
            screenKey = key
            verified = null
        }
    }

    @Synchronized fun endInspection() { verified = null }
}
