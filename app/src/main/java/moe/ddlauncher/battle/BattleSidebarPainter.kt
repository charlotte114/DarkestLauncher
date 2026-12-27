package moe.ddlauncher.battle

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import moe.ddlauncher.battle.BattleSidebarView.Companion.FOOTER_Y
import moe.ddlauncher.battle.BattleSidebarView.Companion.INTERACT_Y
import moe.ddlauncher.battle.BattleSidebarView.Companion.LIST_TOP
import moe.ddlauncher.battle.BattleSidebarView.Companion.ROW
import kotlin.math.min

/** 侧栏使用与游戏底栏相近的炭黑底、断口铁框和墨线。亮色只标记操作，不铺在背景上。 */
internal class BattleSidebarPainter(private val art: BattleArt) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val muted = tint(.86f, .85f)
    private val dim = tint(.12f, .43f)
    private val doorTint = ColorMatrixColorFilter(ColorMatrix().apply {
        setSaturation(0f)
        postConcat(ColorMatrix().apply { setScale(2.5f, 2.1f, 1.38f, 1f) })
    })
    private val letters = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        strokeJoin = Paint.Join.ROUND
    }
    private val textBounds = Rect()
    private val bodyPaint = TextPaint(letters).apply {
        textSize = 30f
        textAlign = Paint.Align.LEFT
        color = rgb(0xd2cab6)
    }
    private var lastBody: StaticLayout? = null
    private val dst = RectF()
    private val path = Path()
    private val blood = LinearGradient(0f, -9f, 0f, 9f, rgb(0xa20e06), rgb(0x270100), Shader.TileMode.CLAMP)
    private fun sectorFill(color: Int) = RadialGradient(0f, 0f, TargetFan.RADIUS,
        intArrayOf(rgb(0x070506), rgb(color), rgb(0x080606)), floatArrayOf(.24f, .63f, 1f), Shader.TileMode.CLAMP)
    // 中间透出场景，两侧压暗承托铁框。背景单独调透明度，图标、描边和文字不一起淡化。
    private val panelShade = LinearGradient(-SkillPanel.WIDTH / 2f, 0f, SkillPanel.WIDTH / 2f, 0f,
        intArrayOf(0xff080506.toInt(), 0xb0040304.toInt(), 0xb0040304.toInt(), 0xff080506.toInt()),
        floatArrayOf(0f, .27f, .73f, 1f), Shader.TileMode.CLAMP)
    private val enemyFill = sectorFill(0x740e08)
    private val allyFill = sectorFill(0x1c4546)
    private val signs = intArrayOf(-1, 1)
    private var half = 0f

    fun draw(
        canvas: Canvas, panels: RaidPanels, left: Boolean, width: Float,
        scroll: Float, pressed: BattleAction?, monster: MonsterPress?, passReady: Boolean,
    ) = with(canvas) {
        half = width / 2f
        background(left)
        val battle = panels.content
        val explore = panels.explore
        val camp = explore?.camp
        if (!left && camp != null) return@with campPanel(camp, pressed)
        val exploring = explore != null || panels.state == RaidState.Exploring
        when {
            left && explore != null -> party(explore, pressed)
            !left && panels.showingDetails -> details(explore?.details ?: battle?.details, exploring)
            battle != null -> battlePanel(battle, left, panels.input == null, scroll, pressed, monster, passReady)
            else -> idle(left)
        }
        if (!left) {
            if (exploring) {
                interact(explore?.interaction != null, pressed == BattleAction.Interact)
            }
            if (monster?.aiming == true) return@with cancelAim(pressed == BattleAction.Cancel)
            val gap = if (battle == null) 0f else min(54f, (half - 8f) * .5f)
            if (battle != null) cancel(-gap, battle.allows(BattleAction.Cancel), pressed == BattleAction.Cancel)
            torch(gap, panels.input?.torch, pressed == BattleAction.Torch)
        }
    }

    private fun Canvas.party(s: ExploreSnapshot, pressed: BattleAction?) {
        val hero = s.party.singleOrNull { it.guid == s.selected }
        heroCrest(hero?.let { art.hero(it.id) }, waiting = false)
        val camp = s.camp
        for ((i, unit) in s.party.withIndex()) if (unit.rank in 1..ROWS) {
            target(unit, team = true, area = false, pressed = (pressed as? BattleAction.Hero)?.guid == unit.guid,
                party = s, stress = camp?.stress?.getOrNull(i))
        }
        if (camp == null) {
            button(0f, 974f, art.ability(hero?.id.orEmpty(), "generic_move"), "移动", s.canMove,
                s.moving, pressed == BattleAction.Move, small = true)
            return
        }
        val targeting = camp.ready && camp.phase == SKILL_PHASE && camp.selected >= 0
        val hint = when {
            targeting -> "选择队友"
            camp.ready && camp.phase == MEAL_PHASE -> "双击用餐"
            camp.ready && camp.phase == SKILL_PHASE -> "点选英雄"
            else -> "扎营中"
        }
        label(hint, 0f, FOOTER_Y, 29f, if (targeting) VERDIGRIS else BONE)
    }

    private fun Canvas.campPanel(camp: CampState, pressed: BattleAction?) {
        val meal = camp.phase == MEAL_PHASE
        val skills = camp.phase == SKILL_PHASE
        val saved = save()
        if (meal || skills) {
            translate(0f, 71f)
            image(art.ornament(RaidOrnament.WHEEL), 152f, 152f)
            drawCircle(0f, 0f, 49f, ink(INK))
            image(art.ornament(if (meal) RaidOrnament.MEAL else RaidOrnament.HOURGLASS), 94f, 94f)
            val title = if (meal) "食物 ${camp.food ?: "–"}" else "时间 ${camp.points}"
            label(title, 0f, 79f, 30f, GOLD)
        } else {
            translate(0f, 540f)
            image(art.ornament(RaidOrnament.CAMPFIRE), min(200f, half * 2 - 24f), 200f, muted)
        }
        restoreToCount(saved)
        for (i in 0 until ROWS) {
            val y = LIST_TOP + i * ROW
            if (meal) {
                val option = camp.meals.getOrNull(i) ?: continue
                button(0f, y + 74f, art.meal(i), "${option.amount} 份", camp.ready && option.enabled,
                    false, (pressed as? BattleAction.Meal)?.index == i, tall = true)
            } else if (skills) {
                val skill = camp.skills.getOrNull(i) ?: continue
                val enabled = camp.ready && skill.enabled
                val hold = if (enabled && !skill.targeted) " · 长按" else ""
                button(0f, y + 61f, art.campSkill(skill.id), art.campLabel(skill.id), enabled,
                    i == camp.selected, (pressed as? BattleAction.CampSkill)?.index == i, subtitle = "耗时 ${skill.cost}$hold")
            }
        }
        if (!skills) return
        if (camp.selected >= 0) {
            cancel(0f, camp.ready, pressed == BattleAction.CampCancel)
        } else {
            val rest = camp.ready && camp.canRest
            button(0f, 974f, art.ornament(RaidOrnament.CAMPFIRE), if (rest) "长按休息" else "休息",
                rest, false, pressed == BattleAction.Rest, small = true)
        }
    }

    private fun Canvas.battlePanel(
        s: BattleSnapshot, left: Boolean, waiting: Boolean, scroll: Float, pressed: BattleAction?,
        monster: MonsterPress?, passReady: Boolean,
    ) {
        val moving = s.selected == s.skills.size
        val team = !left && (moving || s.friendly)
        if (left) {
            heroCrest(art.hero(s.actor.id), waiting)
        } else if (monster?.aiming == true && monster.target != null) {
            // 手指可能盖住整张卡，提示和站位放在列表上方，不挡原版属性栏。
            s.targets.singleOrNull { it.guid == monster.target?.guid }?.let {
                pennant(0f, 45f, it.rankLabel, team, active = true)
            }
            val hint = when {
                moving -> "松手移动"
                s.area && !team -> "松手群攻"
                else -> "松手施放"
            }
            label(hint, 0f, 104f, 30f, GOLD)
            label("滑动换目标", 0f, 148f, 26f, BONE)
        } else {
            targetCrest(team, waiting || monster?.cancelled == true)
            val title = when {
                monster?.cancelled == true -> "已取消"
                monster?.aiming == true -> "松手取消"
                waiting -> "行动中"
                moving -> "选择位置"
                s.area -> if (team) "友方群体" else "敌方群体"
                else -> "选择目标"
            }
            label(title, 0f, 150f, 30f, if (waiting) ASH else if (team) VERDIGRIS else BONE,
                min(190f, half * 2f - 26f))
        }
        if (left) {
            val saved = save()
            clipRect(-half, LIST_TOP, half, LIST_TOP + ROWS * ROW)
            val first = scroll.toInt()
            for (i in first until min(first + ROWS + 1, s.skills.size)) {
                val skill = s.skills[i]
                val y = LIST_TOP + 76f + (i - scroll) * ROW
                button(0f, y, art.ability(s.actor.id, skill.icon), art.label(s.actor.id, skill.id),
                    skill.enabled, i == s.selected, (pressed as? BattleAction.Skill)?.index == i)
            }
            if (s.skills.size > ROWS) {
                val x = -half + 8f
                val step = ROW * ROWS / s.skills.size
                line(x, LIST_TOP, x, LIST_TOP + ROWS * ROW, IRON, 4f)
                line(x, LIST_TOP + scroll * step, x, LIST_TOP + (scroll + ROWS) * step, 0x78633e, 5f)
            }
            restoreToCount(saved)
            val gap = min(52f, (half - 8f) * .5f)
            button(-gap, 974f, art.ability(s.actor.id, "generic_move"), "移动", s.moveEnabled,
                moving, pressed == BattleAction.Move, small = true)
            val pass = when {
                !s.passEnabled -> "跳过"
                passReady -> "松手跳过"
                else -> "长按跳过"
            }
            button(gap, 974f, art.ability(s.actor.id, "generic_pass"), pass, s.passEnabled,
                false, pressed == BattleAction.Pass, small = true)
        } else {
            val saved = save()
            clipRect(-half, LIST_TOP, half, LIST_TOP + ROWS * ROW)
            for (unit in s.targets) if (unit.rank in 1..ROWS) {
                target(unit, team, s.area, (pressed as? BattleAction.Target)?.guid == unit.guid)
            }
            restoreToCount(saved)
        }
    }

    /** 上下两个独立命令与列表一起收起，垂直滚动只改变中间的技能。 */
    fun skillPanel(canvas: Canvas, s: BattleSnapshot, scroll: Float, pressed: BattleAction?,
                   expanded: Boolean, openness: Float, handleDown: Boolean, interacting: Boolean,
                   inward: Float, passReady: Boolean) = with(canvas) {
        half = SkillPanel.WIDTH / 2f
        if (openness > 0f) {
            val saved = save()
            scale(inward, 1f)
            clipRect(SkillPanel.START - 5f, 0f, SkillPanel.START + SkillPanel.WIDTH + 6f, 1080f)
            translate(SkillPanel.CENTER_X - SkillPanel.WIDTH * (1f - openness), SkillPanel.CENTER_Y)
            scale(inward, 1f)
            val h = SkillPanel.height(s.skills.size) / 2f
            val command = SkillPanel.commandOffset(s.skills.size)
            val move = s.selected == s.skills.size
            button(0f, -command, art.ability(s.actor.id, "generic_move"), "", s.moveEnabled,
                move, pressed == BattleAction.Move)
            button(0f, command, art.ability(s.actor.id, "generic_pass"), "", s.passEnabled,
                false, pressed == BattleAction.Pass)
            val shade = ink(0x070506)
            if (!interacting) shade.shader = panelShade
            shade.alpha = if (interacting) 218 else 176
            drawRect(-half, -h, half, h, shade)
            shade.shader = null
            frame(half - 6f, h + 1f, 0x443a30, false)
            for (d in signs) {
                line(d * (half - 14f), -h + 7, d * (half - 14f), h - 7, IRON, 3f)
                rail(d * (h - 7f), half - 7f, 0x252122)
                rail(d * (h + 1f), half + 4f, 0x6b5637)
                val seal = save()
                translate(0f, d * (h + 1f))
                image(art.ornament(RaidOrnament.SCROLL_PIP), 29f, 29f)
                restoreToCount(seal)
            }
            val rows = save()
            clipRect(-half + 12f, -h + 9f, half - 12f, h - 9f)
            val first = scroll.toInt()
            val visible = SkillPanel.VISIBLE
            for (i in first until min(first + visible + 1, s.skills.size)) {
                val skill = s.skills[i]
                val y = -h + (.5f + i - scroll) * SkillPanel.ROW
                button(0f, y, art.ability(s.actor.id, skill.icon), "",
                    skill.enabled, i == s.selected, (pressed as? BattleAction.Skill)?.index == i)
            }
            restoreToCount(rows)
            if (s.skills.size > visible) {
                val x = inward * (-half + 14f)
                val start = -h + 26f
                val step = -2f * start / s.skills.size
                line(x, start, x, -start, 0x41372c, 5f)
                line(x, start + scroll * step, x, start + (scroll + visible) * step, BRASS, 5f)
                translate(x, start + (scroll + visible / 2f) * step)
                image(art.ornament(RaidOrnament.SCROLL_PIP), 25f, 25f)
            }
            restoreToCount(saved)
            if (passReady) {
                label("松手跳过", inward * (SkillPanel.START + SkillPanel.WIDTH + 90f),
                    SkillPanel.CENTER_Y + command, 30f, GOLD)
            }
        }
        val handle = save()
        scale(inward, 1f)
        translate(SkillPanel.HANDLE / 2f, SkillPanel.CENTER_Y)
        if (handleDown) scale(.94f, .94f)
        foldHandle(expanded, handleDown)
        restoreToCount(handle)
    }

    private fun Canvas.foldHandle(expanded: Boolean, down: Boolean) {
        // 箭头指向面板将要移动的方向。只保留暗金窄边，周围的触摸余量不绘制。
        if (!expanded) scale(-1f, 1f)
        shape(if (down) 0x44120b else 0x0f0907) {
            moveTo(25f, -40f); lineTo(25f, 40f); lineTo(-9f, 33f)
            lineTo(-27f, 0f); lineTo(-9f, -33f)
        }
        drawPath(path, ink(INK, 10f))
        drawPath(path, ink(if (down) GOLD else 0x89673b, 3f))
        val icon = art.ornament(RaidOrnament.FOLD)
        if (icon != null) image(icon, 32f, 48f)
        else shape(GOLD) {
            moveTo(12f, -20f); lineTo(-14f, 0f); lineTo(12f, 20f); lineTo(4f, 0f)
        }
    }

    private fun Canvas.nameStrip(w: Float, h: Float) {
        val strip = art.ornament(RaidOrnament.MOVE_NAME) ?: return
        dst.set(-w / 2, -h / 2, w / 2, h / 2)
        imagePaint.colorFilter = null
        drawBitmap(strip, null, dst, imagePaint)
    }

    /** 详情与触点之间留出拇指的宽度，首尾技能也能看清整张卡片。 */
    fun skillInfo(canvas: Canvas, s: BattleSnapshot, index: Int, inward: Float, y: Float) = with(canvas) {
        val skill = s.skills[index]
        val info = skill.info ?: return@with
        val body = lastBody?.takeIf { it.text.toString() == info.text } ?: run {
            StaticLayout.Builder.obtain(info.text, 0, info.text.length, bodyPaint, 622)
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED)
                .setIncludePad(false).setLineSpacing(3f, 1f).setMaxLines(19).setEllipsize(TextUtils.TruncateAt.END)
                .build().also { lastBody = it }
        }
        val bodyHeight = if (info.text.isEmpty()) 0f else min(760f, body.height.toFloat())
        val h = (222f + bodyHeight + if (!skill.enabled) 44f else 0f) / 2f
        val card = save()
        translate(inward * (SkillPanel.CENTER_X + 521f), y.coerceIn(h + 22f, 1058f - h))
        drawRect(-336f, -h, 336f, h, ink(0x090607).apply { alpha = 247 })
        frame(336f, h, 0x735736, false)
        translate(0f, 48f - h)
        nameStrip(664f, 80f)
        label("${art.label(s.actor.id, skill.id)}  ·  等级 ${info.level}", 0f, 0f, 38f, GOLD, 610f)
        label("发动站位  ${SkillInfo.ranks(info.launch)}", 0f, 58f, 29f, BONE, 600f)
        label("目标  ${info.range}", 0f, 99f, 29f, BONE, 600f)
        rail(132f, 310f, IRON)
        if (bodyHeight > 0) {
            val saved = save()
            translate(-body.width / 2f, 149f)
            scale(1f, bodyHeight / body.height)
            body.draw(this)
            restoreToCount(saved)
        }
        if (!skill.enabled) label("当前不可用", 0f, 178f + bodyHeight, 30f, 0xd65b36, 610f)
        restoreToCount(card)
    }

    /** 右侧模式仅反转扇面和箭头，头像、站位旗和血量保持正向。 */
    fun wheel(canvas: Canvas, s: BattleSnapshot, active: SkillWheel, inward: Float) = with(canvas) {
        val fan = active.fan
        if (fan != null) {
            val sectors = save()
            scale(inward, 1f)
            for (i in fan.units.indices) {
                val start = fan.left(i)
                val sweep = fan.right(i) - start
                val hot = active.index == i
                path.rewind()
                val r = TargetFan.RADIUS
                val inner = TargetFan.ENTER
                path.arcTo(-r, -r, r, r, start, sweep, true)
                path.arcTo(-inner, -inner, inner, inner, start + sweep, -sweep, false)
                path.close()
                val fill = ink(0x0a0707)
                if (hot) fill.shader = if (s.friendly) allyFill else enemyFill
                fill.alpha = if (hot) 249 else 224
                drawPath(path, fill)
                fill.shader = null
                drawPath(path, ink(INK, 10f))
                drawPath(path, ink(if (hot) BRASS else 0x554332, if (hot) 5f else 3f))
                drawArc(-r + 9f, -r + 9f, r - 9f, r - 9f, start, sweep, false, ink(if (hot) GOLD else IRON, 3f))
                val mark = save()
                rotate(fan.angle(i))
                translate(158f, 0f)
                if (!hot) scale(.7f, .7f)
                val arrow = art.ornament(RaidOrnament.FOLD)
                if (arrow != null) {
                    scale(-1f, 1f)
                    image(arrow, 38f, 60f, if (hot) null else muted)
                } else shape(if (hot) GOLD else BRASS) {
                    moveTo(-16f, -19f); lineTo(20f, 0f); lineTo(-16f, 19f); lineTo(-5f, 0f)
                }
                restoreToCount(mark)
            }
            restoreToCount(sectors)
            for ((i, unit) in fan.units.withIndex()) {
                val cell = save()
                translate(inward * fan.x(i), fan.y(i))
                val hot = active.index == i
                val r = if (hot) 55f else 49f
                drawRect(-r, -r, r, r, ink(if (s.friendly) 0x0a1415 else 0x130a09))
                val portrait = if (s.friendly) art.hero(unit.id) else art.monster(unit.id, unit.corpse)
                if (portrait != null) image(portrait, 2 * r, 2 * r, if (hot) null else muted)
                else label(unit.rankLabel, 0f, 0f, 39f, BONE, 94f)
                frame(r, r, if (hot) GOLD else if (s.friendly) 0x376467 else 0x882e1f, hot)
                pennant(9f - r, 17f - r, unit.rankLabel, s.friendly, true)
                translate(0f, r)
                scale(.84f, .84f)
                health(unit, 0f)
                restoreToCount(cell)
            }
        }
        val target = active.target
        drawCircle(0f, 0f, TargetFan.RETURN, ink(INK).apply { alpha = 239 })
        image(art.ornament(RaidOrnament.WHEEL), 186f, 186f)
        drawCircle(0f, 0f, 51f, ink(INK))
        val cancel = art.ornament(RaidOrnament.CANCEL)
        if (cancel != null) image(cancel, 80f, 80f, if (target == null) null else muted)
        else for (d in signs) line(-21f, -21f * d, 21f, 21f * d, if (target == null) GOLD else ASH, 8f)
        if (fan == null && !active.pending) label("无可用目标", inward * 210f, 0f, 29f, BONE, 180f)
    }

    private fun rgb(color: Int) = color or -0x1000000

    private fun tint(saturation: Float, gain: Float) = ColorMatrixColorFilter(ColorMatrix().apply {
        setSaturation(saturation)
        postConcat(ColorMatrix().apply { setScale(gain, gain, gain, 1f) })
    })

    private fun ink(color: Int, stroke: Float = 0f): Paint {
        paint.color = rgb(color)
        paint.style = if (stroke > 0f) Paint.Style.STROKE else Paint.Style.FILL
        paint.strokeWidth = stroke
        return paint
    }

    private fun Canvas.line(x: Float, y: Float, endX: Float, endY: Float, color: Int, stroke: Float) =
        drawLine(x, y, endX, endY, ink(color, stroke))

    private inline fun Canvas.shape(color: Int, trace: Path.() -> Unit) {
        path.rewind()
        path.trace()
        path.close()
        drawPath(path, ink(color))
    }

    private fun Canvas.label(
        value: String, x: Float, y: Float, size: Float, color: Int, limit: Float = min(206f, half * 2 - 18f),
    ) {
        if (value.isEmpty()) return
        letters.textSize = size
        letters.textScaleX = 1f
        letters.letterSpacing = if (value.length <= 4) .04f else 0f
        val width = letters.measureText(value)
        var text = value
        if (width > limit) {
            letters.textSize = maxOf(size * .77f, size * limit / width)
            letters.textScaleX = (limit / letters.measureText(value)).coerceIn(.85f, 1f)
            text = TextUtils.ellipsize(value, letters, limit, TextUtils.TruncateAt.END).toString()
        }
        letters.getTextBounds(text, 0, text.length, textBounds)
        val base = y - textBounds.exactCenterY()
        letters.style = Paint.Style.STROKE
        letters.strokeWidth = if (size >= 26f) 6f else 4f
        letters.color = rgb(INK)
        drawText(text, x, base + 1f, letters)
        letters.style = Paint.Style.FILL
        letters.color = rgb(color)
        drawText(text, x, base, letters)
    }

    // 选中时恢复素材本色，而不是对高光再做增亮。透明图的黑色墨线保持不变。
    private fun Canvas.image(bitmap: Bitmap?, width: Float, height: Float, filter: ColorMatrixColorFilter? = null) {
        if (bitmap == null || bitmap.isRecycled) return
        val scale = min(width / bitmap.width, height / bitmap.height)
        val x = bitmap.width * scale / 2f
        val y = bitmap.height * scale / 2f
        dst.set(-x, -y, x, y)
        imagePaint.colorFilter = filter
        drawBitmap(bitmap, null, dst, imagePaint)
    }

    /** 参照原版 panel_banner 的伸出尖角和斜缺口，断口固定，重绘时不闪烁。 */
    private fun Canvas.rail(y: Float, span: Float, color: Int = IRON) {
        line(-span, y, span, y, INK, 11f)
        shape(color) {
            moveTo(-span, y + 1f); lineTo(-span + 13f, y - 3f)
            lineTo(-span * .42f, y - 2f); lineTo(-span * .42f + 5f, y + 2f)
            lineTo(-span * .42f + 3f, y - 2f); lineTo(span - 9f, y - 3f)
            lineTo(span, y); lineTo(span - 18f, y + 3f)
            lineTo(span * .27f, y + 2f); lineTo(span * .27f - 6f, y - 3f)
            lineTo(span * .27f - 4f, y + 2f); lineTo(-span + 20f, y + 3f)
        }
    }

    private fun Canvas.background(left: Boolean) {
        drawRect(-half, 0f, half, 1080f, ink(0x020203))
        val saved = save()
        translate(if (left) half - 8f else 8f - half, 540f)
        rotate(90f)
        rail(0f, 534f, 0x211f20)
        rail(if (left) 6f else -6f, 493f, 0x111012)
        restoreToCount(saved)
        rail(180f, half - 2f)
        rail(912f, half - 2f)
    }

    /** 头部及列表空闲时只保留棘轮和守卫剪影，操作按钮另画。 */
    private fun Canvas.idle(left: Boolean) {
        val saved = save()
        translate(0f, 89f)
        image(art.ornament(RaidOrnament.WHEEL), 154f, 154f)
        translate(0f, 457f)
        if (left) scale(-1f, 1f)
        image(art.ornament(RaidOrnament.SENTINEL), min(half * 2 - 24f, 250f), 360f)
        restoreToCount(saved)
    }

    /** 原版决心徽章与经验刻度；保留前七项抗性的原版位置，右下角改为美德概率。 */
    private fun Canvas.details(sheet: HeroDetails?, exploring: Boolean) {
        val saved = save()
        translate(0f, 68f)
        image(art.ornament(RaidOrnament.WHEEL), 146f, 146f)
        drawCircle(0f, 0f, 46f, ink(INK))
        val seal = sheet?.let { art.resolve(it.level) }
        if (seal != null) image(seal, 104f, 104f, muted)
        else drawCircle(0f, 0f, 38f, ink(IRON, 5f))
        label(sheet?.level?.toString() ?: "–", 0f, -1f, 43f, BONE, 58f)
        restoreToCount(saved)
        sheet?.progress?.let { progress ->
            val span = min(64f, half - 20f)
            line(-span, 124f, span, 124f, IRON, 6f)
            if (progress > 0f) line(-span, 124f, (2f * progress - 1f) * span, 124f, 0x735c38, 5f)
        }
        label("抗性 · 美德", 0f, 151f, 27f, BONE)
        val gap = min(54f, (half - 8f) * .5f)
        val step = if (exploring) 135f else ROW
        val icon = min(gap * 1.65f, if (exploring) 70f else 82f)
        fun stat(i: Int, mark: Bitmap?, fallback: String, value: String?, tint: ColorMatrixColorFilter? = null) {
            val cx = if (i % 2 == 0) -gap else gap
            val cy = LIST_TOP + (i / 2 + .5f) * step
            val cell = save()
            translate(cx, cy - 21f)
            if (mark == null) label(fallback, 0f, 0f, 24f, ASH, 2f * gap - 6f)
            else image(mark, icon, icon, if (value == null) dim else tint)
            restoreToCount(cell)
            label(value ?: "–", cx, cy + icon * .43f, min(30f, gap * .72f),
                if (value == null) ASH else BONE, 2f * gap - 11f)
        }
        for (kind in Resistance.entries) {
            val value = sheet?.resistances?.getOrNull(kind.ordinal)
            stat(kind.ordinal, art.resistance(kind), kind.label, value?.let { "$it%" })
        }
        stat(7, art.ornament(RaidOrnament.VIRTUE), "美德", sheet?.virtuePercent, muted)
        // 暗铁菱钉分隔相邻行，避开左右两列数字。
        for (i in 1..3) {
            val y = LIST_TOP + step * i
            shape(0x443c32) { moveTo(0f, y - 7f); lineTo(5f, y); lineTo(0f, y + 7f); lineTo(-5f, y) }
        }
        if (exploring) rail(734f, half - 10f)
    }

    private fun Canvas.heroCrest(hero: Bitmap?, waiting: Boolean) {
        val saved = save()
        translate(0f, 90f)
        image(art.ornament(RaidOrnament.WHEEL), half * 2f - 12f, 186f)
        val r = min(60f, half - 16f)
        drawRect(-r, -r, r, r, ink(INK))
        image(hero, 2 * r - 4f, 2 * r - 4f, if (waiting) dim else muted)
        frame(r, r, if (waiting) IRON else 0x77613f, false)
        restoreToCount(saved)
    }

    private fun Canvas.targetCrest(team: Boolean, waiting: Boolean) {
        val saved = save()
        translate(0f, 71f)
        val wheel = art.ornament(RaidOrnament.WHEEL)
        if (wheel != null) image(wheel, 152f, 152f) else drawCircle(0f, 0f, 53f, ink(IRON, 7f))
        drawCircle(0f, 0f, 49f, ink(INK))
        if (team) arrows(if (waiting) ASH else VERDIGRIS) else combatMark(waiting)
        restoreToCount(saved)
    }

    private fun Canvas.combatMark(disabled: Boolean) {
        val mark = art.ornament(RaidOrnament.COMBAT)
        if (mark != null) image(mark, 100f, 124f, if (disabled) dim else muted)
        else {
            // 缺失图集时保留交叉剑的轮廓。
            for (d in signs) {
                line(-26f * d, -32f, 26f * d, 32f, ASH, 7f)
                line(6f * d, 26f, 26f * d, 10f, ASH, 5f)
            }
        }
    }

    private fun Canvas.arrows(color: Int) {
        repeat(2) {
            shape(color) {
                moveTo(-38f, 3f); lineTo(-23f, -30f); lineTo(-20f, -17f); lineTo(8f, -32f)
                quadTo(37f, -43f, 35f, 0f); quadTo(28f, -30f, 8f, -20f)
                lineTo(-13f, -9f); lineTo(-2f, -1f)
            }
            shape(0x284445) { moveTo(-38f, 3f); lineTo(-13f, -9f); lineTo(-2f, -1f) }
            rotate(180f)
        }
    }

    private fun Canvas.frame(w: Float, h: Float, metal: Int, hot: Boolean) {
        drawRect(-w, -h, w, h, ink(INK, 12f))
        drawRect(-w, -h, w, h, ink(metal, if (hot) 6f else 4.5f))
        for (dx in signs) for (dy in signs) {
            val saved = save()
            translate(w * dx, h * dy)
            scale(-dx.toFloat(), -dy.toFloat())
            val tip = if (hot) -9f else -6f
            shape(INK) {
                moveTo(tip - 3, 0f); lineTo(-4f, -4f); lineTo(0f, tip - 3)
                lineTo(5f, 1f); lineTo(14f, 4f); lineTo(5f, 6f); lineTo(3f, 15f)
            }
            shape(metal) {
                moveTo(tip, 0f); lineTo(-2f, -2f); lineTo(0f, tip); lineTo(3f, 0f)
                lineTo(11f, 2f); lineTo(3f, 3f); lineTo(1f, 10f)
            }
            if (dx == dy) line(15f, -3f, 21f, 4f, INK, 2.4f)
            else line(-3f, 23f, 4f, 18f, INK, 2.4f)
            restoreToCount(saved)
        }
    }

    private fun Canvas.pointers(x: Float, color: Int) {
        for (d in signs) {
            val edge = x * d
            shape(color) {
                moveTo(edge - d * 10f, 0f); lineTo(edge + d * 11f, -10f)
                lineTo(edge + d * 6f, -1f); lineTo(edge + d * 10f, 8f)
            }
        }
    }

    private fun Canvas.button(
        x: Float, y: Float, bitmap: Bitmap?, name: String, enabled: Boolean,
        selected: Boolean, pressed: Boolean, small: Boolean = false, tall: Boolean = false, subtitle: String? = null,
    ) {
        val saved = save()
        translate(x, y)
        val scale = (if (small) min(1f, (half - 8f) / (if (x == 0f) 70f else 100f)) else 1f) * if (pressed) .93f else 1f
        scale(scale, scale)
        val r = when {
            small -> 39.5f
            tall -> 60f
            subtitle != null -> 43f
            name.isEmpty() -> 47f
            else -> 53f
        }
        val w = if (tall) r * .5f else r
        val hot = enabled && (selected || pressed)
        val color = if (hot) GOLD else if (enabled) BONE else ASH
        if (hot && !small && half - x >= 94f) pointers(79f, GOLD)
        drawRect(-w, -r, w, r, ink(INK))
        if (bitmap != null) image(bitmap, 2 * w, 2 * r, if (!enabled) dim else if (hot) null else muted)
        else label("?", 0f, -2f, w, color)
        val inset = if (hot) 5f else 2f
        val edge = r + inset
        frame(w + inset, edge, if (hot) 0xaf8d49 else if (enabled) 0x423e37 else IRON, hot)
        if (hot) {
            shape(INK) { moveTo(0f, -edge - 11f); lineTo(11f, -edge); lineTo(0f, 10f - edge); lineTo(-11f, -edge) }
            shape(GOLD) { moveTo(0f, -edge - 7f); lineTo(6f, -edge); lineTo(0f, 6f - edge); lineTo(-6f, -edge) }
        }
        if (!enabled) {
            val cx = w - 10f
            val cy = r - 10f
            drawRect(cx - 15f, cy - 18f, cx + 14f, cy + 13f, ink(INK))
            drawRect(cx - 6f, cy - 12f, cx + 6f, cy - 2f, ink(0x68645c, 4f))
            drawRect(cx - 10f, cy - 4f, cx + 10f, cy + 10f, ink(ASH))
            line(cx, cy - 1f, cx, cy + 6f, INK, 4f)
        }
        val compact = small || subtitle != null
        val limit = if (small && x != 0f) 96f else min(206f, half * 2 - 18f)
        label(name, 0f, if (compact) 65f else r + 27f, if (compact) 26f else 28f, color, limit)
        if (subtitle != null) label(subtitle, 0f, 97f, 23f, if (enabled) BRASS else ASH)
        restoreToCount(saved)
    }

    private val BattleUnit.rankLabel get() = if (size == 1) rank.toString() else "$rank–${rank + size - 1}"

    private fun Canvas.target(
        unit: BattleUnit, team: Boolean, area: Boolean, pressed: Boolean, party: ExploreSnapshot? = null,
        stress: Int? = null,
    ) {
        val slots = unit.size.coerceIn(1, ROWS + 1 - unit.rank)
        val top = LIST_TOP + (unit.rank - 1) * ROW
        val camp = party?.camp
        val active = unit.enabled && (camp == null || camp.ready && camp.phase == SKILL_PHASE)
        val selected = party?.selected == unit.guid
        val swap = camp == null && party?.moving == true && active && !selected
        val recipient = camp != null && camp.selected >= 0 && active
        val hot = if (party == null) active && (area || team || pressed)
            else (camp == null || active) && (selected || swap || recipient || pressed)
        val metal = when {
            recipient -> VERDIGRIS
            selected -> BRASS
            !active -> IRON
            team -> 0x376467
            pressed -> 0xc35636
            hot -> 0x932e1d
            else -> 0x76251b
        }
        // 站位旗、方形头像和贴底血条在原有行内居中；多格怪物仍按整个占位区定位。
        val r = if (slots == 1) 72f else 84f
        val scale = min(1f, (half - 9f) / (r + 14f)) * if (pressed) .94f else 1f
        val saved = save()
        translate(0f, top + slots * ROW / 2f - 4f * scale)
        scale(scale, scale)
        drawRect(-r, -r, r, r, ink(if (!active) 0x090809 else if (team) 0x0a1415 else 0x100d12))
        val portrait = if (team) art.hero(unit.id) else art.monster(unit.id, unit.corpse)
        if (portrait != null) image(portrait, 2 * r - 6f, 2 * r - 6f, if (active) muted else dim)
        else if (unit.corpse) combatMark(!active) else label("?", 0f, -5f, 52f, ASH)
        frame(r, r, metal, hot)
        if (hot) {
            val edge = min(r + 19f, (half - 9f) / scale - 11f)
            pointers(edge, if (selected) GOLD else if (team) VERDIGRIS else 0xb64525)
        }
        pennant((if (slots == 1) 6f else 18f) - r, 20f - r, unit.rankLabel, team, active)
        if (selected || swap || recipient) {
            drawRect(r - 55f, -r, r, 27f - r, ink(INK))
            val tag = if (recipient) "目标" else if (selected) "选中" else "换位"
            label(tag, r - 27f, 13f - r, 23f, if (selected && !recipient) GOLD else VERDIGRIS)
        }
        if (camp != null) {
            // 压力独占血条上方的右下角，不挤占站位旗或目标标签。
            val badge = save()
            translate(r - 62f, r - 30f)
            drawRect(-16f, -15f, 62f, 15f, ink(INK))
            val mark = art.ornament(RaidOrnament.STRESS)
            if (mark != null) image(mark, 28f, 28f) else label("压", 0f, 0f, 21f, BONE)
            label(stress?.toString() ?: "–", 37f, 0f, 23f, 0xc5c5c5, 46f)
            restoreToCount(badge)
        }
        health(unit, r)
        restoreToCount(saved)
        if (slots > 1) {
            val x = -half + 15f
            val bottom = top + slots * ROW - 14f
            line(x, top + 14f, x, bottom, metal, 4f)
            line(x - 3f, top + 14f, x + 10f, top + 14f, metal, 4f)
            line(x - 3f, bottom, x + 10f, bottom, metal, 4f)
        }
    }

    private fun Canvas.pennant(x: Float, y: Float, rank: String, team: Boolean, active: Boolean) {
        val w = if (rank.length == 1) 16f else 28f
        fun cloth(r: Float, color: Int) = shape(color) {
            moveTo(x - w - r, y - 21 - r); lineTo(x + w + r, y - 21 - r)
            lineTo(x + w - 2 + r, y + 25 + r); lineTo(x, y + 17 + r)
            lineTo(x - w + 6 - r, y + 24 + r); lineTo(x - w + 5 - r, y + 19 + r)
            lineTo(x - w + 1 - r, y + 28 + r)
        }
        cloth(4f, INK)
        cloth(0f, if (!active) 0x363332 else if (team) 0x20494a else 0x5b100b)
        line(x - w - 2, y - 20, x + w + 1, y - 20, if (active) 0x705738 else 0x494440, 4f)
        label(rank, x, y - 1, if (rank.length == 1) 30f else 24f, if (active) BONE else ASH, 2 * w - 4)
    }

    private fun Canvas.health(unit: BattleUnit, y: Float) {
        val saved = save()
        translate(0f, y)
        val max = unit.maxHp
        val hp = unit.hp.coerceAtLeast(0)
        drawRect(-72f, -13f, 72f, 13f, ink(INK))
        drawRect(-67f, -9f, 67f, 9f, ink(0x211b1a))
        if (max > 0 && hp > 0) {
            val end = -67f + 134f * hp.coerceAtMost(max) / max
            val fill = ink(0x460b08)
            if (unit.enabled) fill.shader = blood
            drawRect(-67f, -9f, end, 9f, fill)
            fill.shader = null
            line(-67f, -8f, end, -8f, if (unit.enabled) 0xc91c0b else 0x60120d, 2f)
        }
        val value = if (max > 0) "$hp / $max" else "$hp / ?"
        label(value, 0f, 0f, 23f, if (unit.enabled) 0xd8c9af else 0xa29a8b, 118f)
        restoreToCount(saved)
    }

    private inline fun Canvas.plaque(x: Float, y: Float, enabled: Boolean, pressed: Boolean, icon: Canvas.() -> Unit) {
        val saved = save()
        translate(x, y)
        val size = (if (x == 0f) 1f else (kotlin.math.abs(x) - 5f) / 61f) * if (pressed) .94f else 1f
        scale(size, size)
        drawRect(-57f, -57f, 57f, 57f, ink(if (enabled) 0x0d0b09 else 0x080708))
        frame(57f, 57f, if (pressed) GOLD else if (enabled) 0x705738 else IRON, pressed)
        icon()
        restoreToCount(saved)
    }

    private fun Canvas.hand(enabled: Boolean) {
        val hand = art.ornament(RaidOrnament.HAND)
        if (hand != null) image(hand, 94f, 94f, if (enabled) null else dim)
        else shape(if (enabled) BONE else 0x514e48) {
            moveTo(-40f, -40f); lineTo(-10f, -40f); lineTo(22f, -11f)
            lineTo(40f, 32f); lineTo(32f, 37f); lineTo(12f, 6f)
            lineTo(8f, 23f); lineTo(-5f, 18f); lineTo(-13f, 33f)
            lineTo(-24f, 24f); lineTo(-19f, 6f); lineTo(-27f, -17f)
        }
    }

    private fun Canvas.interact(enabled: Boolean, pressed: Boolean) {
        plaque(0f, INTERACT_Y, enabled, pressed) {
            hand(enabled)
            if (enabled && half >= 93f) pointers(74f, BRASS)
        }
    }

    fun interactionButton(canvas: Canvas, button: InteractionButton, pressed: Boolean) = with(canvas) {
        val saved = save()
        translate(button.x, button.y)
        val size = button.scale * if (pressed) .93f else 1f
        scale(size, size)
        val rim = if (pressed) 0xffdf88 else BRASS
        drawCircle(0f, 0f, 65f, ink(INK))
        drawCircle(0f, 0f, 58f, ink(if (pressed) 0x561807 else 0x17100b))
        drawCircle(0f, 0f, 59f, ink(rim, 4.5f))
        drawCircle(0f, 0f, 52f, ink(0x694623, 2f))
        for (d in signs) {
            line(51f * d, -31f, 44f * d, -28f, INK, 5f)
            shape(INK) { moveTo(55f * d, -12f); lineTo(78f * d, 0f); lineTo(55f * d, 12f) }
            shape(rim) { moveTo(57f * d, -6f); lineTo(70f * d, 0f); lineTo(57f * d, 6f) }
        }
        shape(INK) { moveTo(-28f, 48f); lineTo(0f, 82f); lineTo(28f, 48f); lineTo(0f, 55f) }
        shape(rim) { moveTo(-18f, 55f); lineTo(0f, 75f); lineTo(18f, 55f); lineTo(0f, 62f) }
        val door = if (button.kind == PropKind.DOOR) art.ornament(RaidOrnament.DOOR) else null
        if (door != null) image(door, 76f, 76f, doorTint)
        else {
            scale(.86f, .86f)
            hand(true)
        }
        restoreToCount(saved)
    }

    private fun Canvas.cancelAim(pressed: Boolean) {
        val saved = save()
        translate(0f, FOOTER_Y)
        val w = min(99f, half - 11f)
        drawRect(-w, -61f, w, 61f, ink(if (pressed) 0x48110b else 0x170c0a))
        frame(w, 61f, if (pressed) GOLD else 0x932e1d, pressed)
        for (d in signs) line(-20f, -21f + d * 20f, 20f, -21f - d * 20f, if (pressed) GOLD else 0xc35636, 10f)
        label("取消", 0f, 30f, 33f, if (pressed) GOLD else BONE)
        restoreToCount(saved)
    }

    private fun Canvas.cancel(x: Float, enabled: Boolean, pressed: Boolean) {
        plaque(x, FOOTER_Y, enabled, pressed) {
            val cross = art.ornament(RaidOrnament.CANCEL)
            if (cross != null) image(cross, 92f, 92f, if (enabled) muted else dim)
            else for (d in signs) line(-31f, d * 34f, 31f, d * -34f, if (enabled) 0x922015 else ASH, 16f)
        }
    }

    private fun Canvas.torch(x: Float, state: TorchState?, pressed: Boolean) {
        val enabled = state?.enabled == true
        val narrow = x > 0f && x < 46f
        plaque(x, FOOTER_Y, enabled, pressed) {
            val saved = save()
            translate(-24f, 11f)
            val icon = art.ornament(RaidOrnament.TORCH)
            if (icon != null) image(icon, 38f, 78f, if (enabled) null else dim)
            else line(-9f, 36f, 7f, -29f, if (enabled) BRASS else ASH, 10f)
            restoreToCount(saved)
            // 静态火焰与下箭头区分减光和使用背包火把；只标引擎实际亮度。
            shape(if (enabled) 0x9f3d19 else 0x46423e) {
                moveTo(-28f, -20f); quadTo(-39f, -30f, -27f, -43f); lineTo(-27f, -34f)
                lineTo(-13f, -53f); lineTo(-10f, -34f); lineTo(-4f, -41f)
                quadTo(2f, -23f, -11f, -17f)
            }
            shape(if (enabled) 0xe9a54a else 0x666059) {
                moveTo(-25f, -22f); lineTo(-16f, -38f); lineTo(-16f, -28f)
                lineTo(-10f, -32f); lineTo(-13f, -19f)
            }
            shape(if (enabled) BRASS else 0x544f47) {
                moveTo(18f, -40f); lineTo(31f, -43f); lineTo(30f, -32f)
                lineTo(26f, -29f); lineTo(30f, -30f); lineTo(29f, -15f)
                lineTo(46f, -24f); lineTo(24f, 6f); lineTo(3f, -23f); lineTo(19f, -15f)
            }
            shape(if (enabled) 0x80663f else 0x36322f) {
                moveTo(3f, -23f); lineTo(24f, -10f); lineTo(24f, 6f)
            }
            if (!narrow && state != null) label(state.light.toString(), 19f, 29f, 31f, if (enabled) GOLD else ASH, 61f)
        }
        if (narrow && state != null) label(state.light.toString(), x, FOOTER_Y + 56f, 26f, if (enabled) GOLD else ASH, 2f * x - 4f)
    }

    private companion object {
        const val INK = 0x000000
        const val IRON = 0x2b2929
        const val GOLD = 0xd7b766
        const val BRASS = 0xb69b60
        const val BONE = 0xb8b09e
        const val ASH = 0x807a72
        const val VERDIGRIS = 0x78a5a4
    }
}
