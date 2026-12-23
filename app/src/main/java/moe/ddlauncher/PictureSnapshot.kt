package moe.ddlauncher

import java.io.File

/** In-process handoff of a verified image; every reused result is hashed from disk again. */
internal object PictureSnapshot {
    private data class Key(val root: String, val geometry: String, val profile: String,
                           val layer: String, val known: Set<String>, val patch: String)
    private val lock = Any()
    private var verified: Key? = null
    private var held: Key? = null
    private var patch: ByteArray? = null

    fun matches(root: File, patch: ByteArray, geometry: WideGeometry, known: Set<String>,
                limit: Int, profile: String?, layer: String?): Boolean {
        val g = WideScreen.wideProfile(geometry)
        val key = Key(root.canonicalPath, g, profile.orEmpty(), layer.orEmpty(), HashSet(known), digest(patch))
        synchronized(lock) {
            if (limit != TextureReadLimit.STOCK || this.patch?.contentEquals(patch) != true || verified != key) return false
            held = key
            return true
        }
    }

    /** The caller has already checked the final state of the files on disk. */
    fun writeFinished(root: File, geometry: WideGeometry?, limit: Int, profile: String?, layer: String?,
                      known: Set<String>, patch: ByteArray?) = synchronized(lock) {
        val g = geometry?.let { WideScreen.wideProfile(it) }
        if (g != null && patch != null && limit == TextureReadLimit.STOCK && held == null) {
            this.patch = patch
            verified = Key(root.canonicalPath, g, profile.orEmpty(), layer.orEmpty(), HashSet(known), digest(patch))
        }
    }

    fun finishUnchanged() = synchronized(lock) {
        if (held != null && verified == held) { held = null; clear() }
    }

    /** Called on a real screen switch. A full-disk check uses beginInspection/endInspection. */
    fun invalidateForScreen(ctx: android.content.Context) = synchronized(this) {
        val key = launchKey(ctx)
        if (key != screenKey) {
            screenKey = key
            held = null
            clear()
        }
    }

    @Synchronized
    fun beginInspection(ctx: android.content.Context) {
        screenKey = launchKey(ctx)
        held = null
        clear()
    }
    @Synchronized fun endInspection() { held = null; clear() }

    private fun launchKey(ctx: android.content.Context): String {
        val apk = java.io.File(ctx.applicationInfo.sourceDir)
        return ctx.packageName + ":" + apk.lastModified() + ":" + apk.length()
    }
    private var screenKey: String? = null

    private fun clear() { verified = null; patch = null }
    private fun digest(b: ByteArray): String = GeometryKey.digest(b)
}
