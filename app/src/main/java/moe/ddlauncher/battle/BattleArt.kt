package moe.ddlauncher.battle

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.LruCache
import moe.ddlauncher.DataPack
import moe.ddlauncher.ModRepo
import moe.ddlauncher.SaveLists
import moe.ddlauncher.SaveSlots
import moe.ddlauncher.SlotMods
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/** 直接沿用当前数据包的墨线和旧化纹理，不把游戏素材打进启动器。 */
internal enum class RaidOrnament(val directory: String, val stem: String) {
    WHEEL("overlays", "torch"),
    TORCH("panels/icons_equip/supply", "inv_supply+torch"),
    HAND("scrolls", "byhand"),
    DOOR("panels/icons_map", "room_entrance"),
    CANCEL("shared/progression", "progression_close"),
    FOLD("shared/widgets", "scrollbar_leftarrow"),
    SCROLL_PIP("shared/widgets", "scrollpip"),
    MOVE_NAME("overlays", "movename_frame"),
    VIRTUE("overlays", "tray_virtued"),
    STRESS("panels/icons_curio_tracker", "stress.curio_tracker"),
    MEAL("scrolls", "eat"),
    HOURGLASS("scrolls", "event_scroll_campingrespite"),
    CAMPFIRE("props/shared", "campfire"),
    COMBAT("overlays", "announcement_combat"),
    SENTINEL("panels", "side_decor"),
}

/** 仅主线程调用。缓存含失败项；文件、解码器和临时图集仅在同一个后台线程使用。 */
internal class BattleArt(context: Context, private val invalidate: () -> Unit) {
    private val app = context.applicationContext
    private val files by lazy { BattleFiles(app) }
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }, "BattleArt")
    }
    private val main = Handler(Looper.getMainLooper())
    private val images = LinkedHashMap<String, Bitmap?>(32, .75f, true)
    private val labels = LinkedHashMap<String, String?>(32, .75f, true)
    private val pending = HashSet<String>()
    private var closed = false
    private var redraw = false

    fun ornament(key: RaidOrnament): Bitmap? = request(images, "ornament/$key") { it.ornament(key) }

    fun hero(id: String): Bitmap? = request(images, "hero/$id") { it.portrait(id) }

    fun resistance(kind: Resistance): Bitmap? = request(images, "resist/${kind.id}") {
        // 原版详情里的小图只有 24px；优先使用同形的 64px 抗性提示墨线图。
        val overlay = if (kind == Resistance.DEATH_BLOW) "poptext_death_avoided" else "poptext_${kind.id}_resist"
        it.symbol("overlays", overlay)
            ?: it.symbol("shared/resistance", "resistance_icon_${kind.id}")
    }

    fun resolve(level: Int): Bitmap? = request(images, "resolve/$level") {
        it.symbol("shared/resolve_level_bar", "resolve_level_bar_number_background_lvl$level")
    }

    fun monster(id: String, corpse: Boolean): Bitmap? =
        request(images, "monster/$id/$corpse") { it.monster(id, corpse) }

    fun ability(hero: String, icon: String): Bitmap? = when (icon) {
        "generic_move", "generic_pass" -> request(images, icon) { it.generic(icon.removePrefix("generic_")) }
        else -> request(images, "ability/$hero/$icon") { it.ability(hero, icon) }
    }

    fun meal(index: Int): Bitmap? = request(images, "meal/$index") {
        it.symbol("panels/icons_equip/provision", "inv_provision+_$index")
    }

    fun campSkill(id: String): Bitmap? = request(images, "camp/$id") { it.campSkill(id) }

    fun campLabel(id: String): String = request(labels, "campLabel/$id") { it.campLabel(id) } ?: id

    fun label(hero: String, skill: String): String = when (skill) {
        "move", "generic_move" -> "移动"
        "pass", "generic_pass" -> "跳过"
        else -> request(labels, "label/$hero/$skill") { it.label(hero, skill) } ?: skill
    }

    private inline fun <T> request(
        cache: LinkedHashMap<String, T?>, key: String, crossinline load: (BattleFiles) -> T?,
    ): T? {
        if (closed || cache.containsKey(key)) return cache[key]
        if (!pending.add(key)) return null
        worker.execute {
            val value = runCatching { load(files) }.getOrNull()
            main.post {
                if (closed) return@post
                pending.remove(key)
                cache[key] = value
                if (cache.size > 96) cache.remove(cache.keys.first())
                if (value != null && !redraw) {
                    redraw = true
                    main.postDelayed({ redraw = false; invalidate() }, 16)
                }
            }
        }
        return null
    }

    fun close() {
        closed = true
        worker.shutdownNow()
        main.removeCallbacksAndMessages(null)
        pending.clear()
        images.clear()
        labels.clear()
    }
}

private class BattleFiles(context: Context) {
    private val mods = runCatching {
        // 启动前启动器已把本存档启用的 MOD 放开到磁盘（project.xml + 非隐藏目录），
        // 所以这里扫到的 enabled 正好就是当前战役启用的集合；覆盖优先级按该存档 persist.game.json 的 applied_ugcs 排。
        val enabled = ModRepo().scan().filter { it.enabled && !it.dir.name.startsWith('.') }
        val slot = context.getSharedPreferences("launch_state", 0).getInt("last_direct_slot", 0)
        val file = SaveSlots.gameFile(slot)
        val refs = runCatching { SaveLists.parse(SaveLists.readBytes(file)).refs(SaveLists.APPLIED) }.getOrNull().orEmpty()
        val orderedIds = SlotMods.Library(enabled).resolve(
            hasSave = true, saveModRefs = refs, savedOrder = emptyList(), savedEnabled = null, presetDirty = false,
        ).enabledIds
        val rank = orderedIds.withIndex().associate { it.value to it.index }
        enabled.sortedBy { rank[it.id] ?: Int.MAX_VALUE }.map { it.dir }
    }.getOrDefault(emptyList())

    // 只展开 DLC 和 features 两个已知层级，不递归搜索资源树。
    private val pack = buildList {
        val nx = DataPack.dir(context)
        for (root in listOf(nx.resolve("overlay"), nx)) {
            if (root != nx) add(root)
            for (dlc in root.resolve("aoc").listFiles().orEmpty()) {
                addAll(dlc.resolve("features").listFiles().orEmpty())
                add(dlc)
            }
        }
        add(nx.resolve("romfs"))
    }
    private val directories = HashMap<String, List<File>>()
    private val locales = HashMap<File, List<File>>()
    private val tables = object : LruCache<File, SkillTable>(6 * 1024 * 1024) {
        override fun sizeOf(key: File, value: SkillTable) = value.size
        override fun create(key: File) = runCatching {
            SkillTable(key.readBytes(), key.extension.equals("loc2", true))
        }.getOrNull()
    }

    private fun dirs(path: String) = directories.getOrPut(path) {
        (mods + pack).map { it.resolve(path) }.filter { it.isDirectory }
    }

    private fun checkId(id: String) {
        require(id.length in 1..128 && id != "." && id != ".." && id.none { it == '/' || it == '\\' || it == '\u0000' })
    }

    private fun image(dirs: List<File>, stem: String): Bitmap? {
        for (dir in dirs) for (ext in listOf("dds", "png")) {
            val file = dir.resolve("$stem.$ext")
            if (!file.isFile) continue
            runCatching { decode(file) }.getOrNull()?.let { return it }
        }
        return null
    }

    fun symbol(dir: String, stem: String) = image(dirs(dir), stem)?.thumbnail()

    fun ornament(key: RaidOrnament): Bitmap? {
        val source = image(dirs(key.directory), key.stem) ?: return null
        // 火把图包含横贯屏幕的明暗度条，只取中央棘轮。等比例高清替换也可用。
        if (key == RaidOrnament.WHEEL) {
            val size = min(source.width, source.height)
            return Bitmap.createBitmap(source, (source.width - size) / 2, 0, size, size).thumbnail()
        }
        // 只裁原版布局及其等比例替换；其他比例的 MOD 图标保持完整。
        val w = source.width
        val h = source.height
        if (key == RaidOrnament.DOOR && w == h && w >= 64) {
            val inset = w / 8
            return Bitmap.createBitmap(source, inset, inset, w - 2 * inset, h - 2 * inset).thumbnail()
        }
        if (key == RaidOrnament.TORCH && h == w * 2 && w >= 36) {
            // 去掉补给栏自带的小格边框，按亮度淡去火把周围的深灰渐变底。
            val inset = w / 9
            return source.cutout(Rect(inset, inset, w - inset, h - inset), rgb = 3f, alpha = 1f, bias = -360f)
        }
        if (key == RaidOrnament.CAMPFIRE && w * 252 == h * 1017) {
            // 营地背景只取中间的篝火和吊锅，避开两侧的背包。
            return Bitmap.createBitmap(source, w * 360 / 1017, 0, h, h).thumbnail()
        }
        if (key == RaidOrnament.HOURGLASS && w * 277 == h * 456) {
            val src = Rect(w * 348 / 456, h * 44 / 277, w * 397 / 456, h * 102 / 277)
            return source.cutout(src, rgb = 2f, alpha = 0f, bias = -300f)
        }
        if ((key == RaidOrnament.HAND || key == RaidOrnament.MEAL) && w * 69 == h * 124) {
            // 原版事件卷轴的手势和餐具居中，两侧为半透明的金色底光。只在入缓存前去底光。
            val src = if (key == RaidOrnament.MEAL) Rect(w * 28 / 124, 0, w * 96 / 124, h)
                else Rect(w * 35 / 124, h * 7 / 69, w * 89 / 124, h * 61 / 69)
            return source.cutout(src, rgb = 0f, alpha = 3f, bias = -510f)
        }
        return when (key) {
            RaidOrnament.SENTINEL, RaidOrnament.MOVE_NAME -> source.thumbnail(360)
            else -> source.thumbnail()
        }
    }

    // 保留原色，只调整透明度；入缓存后仍可在绘制时统一置灰。
    private fun Bitmap.cutout(src: Rect, rgb: Float, alpha: Float, bias: Float): Bitmap {
        val scale = min(1f, 192f / max(src.width(), src.height()))
        val w = (src.width() * scale).toInt()
        val h = (src.height() * scale).toInt()
        val mask = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(floatArrayOf(
                1f, 0f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f, 0f,
                0f, 0f, 1f, 0f, 0f,
                rgb, rgb, rgb, alpha, bias,
            ))
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawBitmap(this, src, Rect(0, 0, w, h), mask)
        }
    }

    fun portrait(hero: String): Bitmap? {
        checkId(hero)
        val dirs = dirs("heroes/$hero")
        val face = image(dirs, "${hero}_A/${hero}_portrait_roster") ?: image(dirs, "${hero}_portrait_roster") ?: return null
        return if (face.width == 85 && face.height == 85) Bitmap.createBitmap(face, 4, 4, 77, 77) else face.thumbnail()
    }

    fun ability(hero: String, icon: String): Bitmap? {
        checkId(hero)
        checkId(icon)
        return image(dirs("heroes/$hero"), "$hero.ability.$icon")?.thumbnail()
    }

    fun campSkill(id: String): Bitmap? {
        checkId(id)
        return symbol("raid/camping/skill_icons", "camp_skill_$id")
    }

    fun generic(name: String): Bitmap? {
        val icon = image(dirs("panels/icons_ability"), "ability_$name") ?: return null
        if (name != "pass" || icon.width != 20 || icon.height != 72) return icon.thumbnail()
        // 原版跳过按钮只有 20×72，截取中间标记，不把整条边框拉成方形。
        return Bitmap.createBitmap(72, 72, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it)
            canvas.drawColor(0xff080504.toInt())
            canvas.drawBitmap(icon, Rect(3, 22, 17, 50), Rect(17, 6, 55, 64), Paint(Paint.FILTER_BITMAP_FLAG))
        }
    }

    fun monster(id: String, corpse: Boolean): Bitmap? {
        checkId(id)
        val base = id.substringBeforeLast('_').takeIf { id.substringAfterLast('_').singleOrNull() in 'A'..'Z' } ?: id
        checkId(base)
        val dirs = dirs("monsters/$base/anim")
        val stem = "$base.sprite.${if (corpse) "dead" else "combat"}"
        val atlas = dirs.map { it.resolve("$stem.atlas") }.firstOrNull { it.length() in 1..262144 } ?: return null
        val text = atlas.readText()
        val sheet = image(dirs, stem) ?: return null
        return try {
            val regions = AtlasRegion.parse(text, sheet.width, sheet.height)
            MonsterPortrait(sheet, regions).draw(base, corpse)
        } finally {
            sheet.recycle()
        }
    }

    fun label(hero: String, skill: String): String? {
        checkId(hero)
        checkId(skill)
        return localized("heroes/$hero") { it.lookup(hero, skill) }
    }

    fun campLabel(id: String): String? {
        checkId(id)
        return localized("raid/camping") { it.lookupCamp(id) }
    }

    private inline fun localized(directory: String, lookup: (SkillTable) -> String?): String? {
        // 只考虑包含相关英雄或营地技能的 MOD 以及本体/DLC 的顶层简中表。
        val owners = dirs(directory).mapNotNull { it.parentFile?.parentFile }.filter { it in mods }
        for (root in owners + pack) {
            val localized = locales.getOrPut(root) {
                root.resolve("localization").listFiles().orEmpty().filter {
                    (it.name.endsWith("schinese.loc2", true) || it.name.endsWith("schinese.loc", true)) &&
                        it.length() in 1..2_097_152
                }.sortedByDescending { it.extension }
            }
            for (file in localized) tables.get(file)?.let(lookup)?.let { return it }
        }
        return null
    }

    private val astcDecode by lazy {
        val cls = Class.forName("ru.darkest.port.Textures")
        check(cls.getDeclaredMethod("ready").apply { isAccessible = true }.invoke(null) == true)
        cls.getDeclaredMethod("astcDecode", ByteArray::class.java, Integer.TYPE, Integer.TYPE).apply { isAccessible = true }
    }

    private fun decode(file: File): Bitmap? {
        if (file.extension == "png") {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, options)
            if (!BattleTexture.validSize(options.outWidth, options.outHeight)) return null
            return BitmapFactory.decodeFile(file.path)
        }
        val texture = DataInputStream(file.inputStream()).use { BattleTexture.read(it) }
        val w = texture.width
        val h = texture.height
        // libddastc: 完整 ASTC + 输出宽高 → RGBA8。按大端读成 RRGGBBAA，交给
        // setPixels 做 Android 的预乘；直接 copyPixelsFromBuffer 会让透明边缘发亮。
        val rgba = astcDecode.invoke(null, texture.astc, w, h) as? ByteArray ?: return null
        if (rgba.size != w * h * 4) return null
        val pixels = ByteBuffer.wrap(rgba).asIntBuffer()
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = IntArray(w)
        for (y in 0 until h) {
            pixels.get(row)
            for (x in row.indices) row[x] = Integer.rotateRight(row[x], 8)
            bitmap.setPixels(row, 0, w, 0, y, w, 1)
        }
        return bitmap
    }

    private fun Bitmap.thumbnail(limit: Int = 192): Bitmap {
        val scale = limit.toFloat() / max(width, height)
        return if (scale >= 1) this else Bitmap.createScaledBitmap(this, max(1, (width * scale).toInt()), max(1, (height * scale).toInt()), true)
    }
}

private class MonsterPortrait(private val sheet: Bitmap, private val parts: Map<String, AtlasRegion>) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun draw(base: String, corpse: Boolean): Bitmap? {
        if (corpse) return parts["dead"]?.let { single(it) }
        if (base == "snail_urchin" && "body" in parts && "shell" in parts) return snail()
        if (base == "jellyfish" && "body" in parts && "tail" in parts) return jelly()
        val part = listOf("head", "face", "skull", "combat", "body", "torso", "shell", "cap").firstNotNullOfOrNull { parts[it] }
            ?: parts.filterKeys { "shadow" !in it && "glow" !in it }.values.maxByOrNull { it.width * it.height }
        return part?.let { single(it) }
    }

    private fun Canvas.piece(part: AtlasRegion, x: Float, y: Float, w: Float, h: Float) {
        save()
        translate(x, y)
        val src = Rect(part.x, part.y, part.right, part.bottom)
        val dst = if (part.rotated) {
            rotate(90f)
            RectF(-h / 2, -w / 2, h / 2, w / 2)
        } else RectF(-w / 2, -h / 2, w / 2, h / 2)
        drawBitmap(sheet, src, dst, paint)
        restore()
    }

    private fun single(part: AtlasRegion): Bitmap? {
        val ratio = min(276f / part.width, 216f / part.height)
        val w = max(1, (part.width * ratio).toInt())
        val h = max(1, (part.height * ratio).toInt())
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(result).piece(part, w / 2f, h / 2f, w.toFloat(), h.toFloat())
        // 只在小图上去透明边，保留原比例交给侧栏居中放置。
        val pixels = IntArray(w * h)
        result.getPixels(pixels, 0, w, 0, 0, w, h)
        val bounds = Rect()
        for (y in 0 until h) for (x in 0 until w) {
            if (pixels[y * w + x] ushr 24 != 0) bounds.union(x, y, x + 1, y + 1)
        }
        if (bounds.isEmpty) return null
        return Bitmap.createBitmap(result, bounds.left, bounds.top, bounds.width(), bounds.height())
    }

    private fun snail(): Bitmap {
        val result = Bitmap.createBitmap(276, 216, Bitmap.Config.ARGB_8888)
        paint.colorFilter = ColorMatrixColorFilter(floatArrayOf(
            1.16f,.10f,0f,0f,0f, 0f,1.37f,.04f,0f,0f, .26f,0f,1.50f,0f,0f, 0f,0f,0f,1f,0f
        ))
        with(Canvas(result)) {
            translate(287f, -1f)
            scale(-266f / 460, 214f / 362)
            piece(parts.getValue("shell"), 170f, 163f, 302f, 310f)
            piece(parts.getValue("body"), 246f, 197f, 382f, 324f)
        }
        return result
    }

    private fun jelly(): Bitmap {
        val result = Bitmap.createBitmap(276, 216, Bitmap.Config.ARGB_8888)
        paint.colorFilter = ColorMatrixColorFilter(floatArrayOf(
            1.19f,.11f,0f,0f,0f, 0f,1.03f,0f,0f,0f, .16f,0f,1.45f,0f,0f, 0f,0f,0f,1f,0f
        ))
        with(Canvas(result)) {
            translate(3f, -6f)
            scale(282f / 400, 276f / 362)
            piece(parts.getValue("tail"), 200f, 403f, 165f, 563f)
            fun tentacle(name: String, dx: Float, y: Float, angle: Float) {
                val part = parts[name] ?: return
                for (side in listOf(-1f, 1f)) {
                    save()
                    translate(200 + side * dx, y)
                    scale(side, 1f)
                    rotate(angle)
                    piece(part, 0f, 0f, .87f * part.width, .87f * part.height)
                    restore()
                }
            }
            tentacle("tentacle02", 91f, 301f, -1f)
            tentacle("tentacle05", 141f, 326f, -4f)
            tentacle("tentacle01", 71f, 326f, 8f)
            piece(parts.getValue("body"), 200f, 102f, 354f, 169f)
        }
        return result
    }
}
