package moe.ddlauncher.battle

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.MessageQueue.OnFileDescriptorEventListener.EVENT_INPUT
import android.os.ParcelFileDescriptor
import android.system.Os
import android.util.Log
import moe.ddlauncher.DdLog

/** 窗口重建也由同一个 Looper 串行撤销、安装监听。没有帧回调或常驻定时任务。 */
internal object BattleEvents {
    val handler by lazy { Handler(HandlerThread("BattleEvents").apply { start() }.looper) }
    external fun install(): Long
    external fun descriptor(): Int
    external fun uninstall()
    external fun version(): Int
    external fun selectionSource(version: Int): Int
    external fun dim(version: Int): Boolean
    external fun hover(version: Int, x: Int, y: Int): Boolean
    external fun endHover()
    external fun submit(version: Int, action: Int, actor: Int, selected: Int, slot: Int,
                        target: Int, rank: Int, count: Int, round: Int, turn: Int, phase: Int,
                        points: Int, food: Int, amount: Int, key: Int, mode: Int, party: IntArray,
                        area: Long, prop: Long, monsterClass: Long): Boolean
    external fun clearPending()
    external fun copy(address: Long, size: Int): ByteArray?
}

internal class BattleSubscription(
    private val app: Context,
    private val layout: BattleLayout,
    private val supported: () -> Boolean,
    private val update: (RaidState) -> Unit,
) {
    private val wheel = layout.wheel
    private val ui = Handler(Looper.getMainLooper())
    private val worker = BattleEvents.handler
    private var signal: ParcelFileDescriptor? = null
    private var reader: BattleReader? = null
    private var installed = false
    @Volatile private var closed = false
    private var inRaid = false
    private val refresh = Runnable { publish() }
    private val settled = Runnable { publish(afterTransition = true) }
    private val animationEnd = Runnable { publish(afterAnimation = true) }

    private fun cancelRefresh() {
        worker.removeCallbacks(refresh)
        worker.removeCallbacks(settled)
        worker.removeCallbacks(animationEnd)
    }

    private fun publish(afterTransition: Boolean = false, afterAnimation: Boolean = false) {
        if (closed || reader == null) return
        val version = BattleEvents.version()
        val state = read(version)
        // 加载、进门、换位和关闭弹窗先更新队形，稍后才释放输入锁，并不总有第二个通知。
        // 同一事件最多一次过渡收尾、一次已知演出结束通知；不循环等待，不补发触摸。
        val explore = state as? ExploreSnapshot
        val camp = explore?.camp
        val delay = explore?.animationMs
        val locked = if (camp != null) !camp.ready else explore?.party?.none { it.enabled } == true
        if (!afterAnimation && delay != null) {
            worker.postDelayed(animationEnd, delay)
        } else if (!afterAnimation && !afterTransition && (state == RaidState.Exploring || locked)) {
            // 用餐结算后原版还要等待全队台词，显示营地技能的第 6 阶段没有独立战斗事件。
            worker.postDelayed(settled, if (camp != null && camp.phase in 4..5) 3600L else 1100L)
        }
        ui.post { if (!closed && version == BattleEvents.version()) update(state) }
    }

    fun start() = worker.post {
        if (closed) return@post
        runCatching {
            check(supported()) { "未知的游戏引擎，保留原操作" }
            System.loadLibrary("dd_battle")
            subscribe(0)
        }.onFailure { fail(it) }
    }

    private fun subscribe(attempt: Int) {
        if (closed) return
        runCatching {
            val base = BattleEvents.install()
            if (base == 0L && attempt < 8) {
                // onStart 可能早于 NSO 映射，只在冷启动有限次等待加载器，不查询战斗状态。
                worker.postDelayed({ subscribe(attempt + 1) }, (100L shl attempt).coerceAtMost(2000L))
                return
            }
            check(base > 0) { "运行时未加载或回调指纹不匹配 ($base)" }
            installed = true
            reader = BattleReader(base, wheel) { addr, bytes -> checkNotNull(BattleEvents.copy(addr, bytes)) }
            val fd = ParcelFileDescriptor.adoptFd(BattleEvents.descriptor().also { check(it >= 0) })
            signal = fd
            val count = ByteArray(8)
            worker.looper.queue.addOnFileDescriptorEventListener(fd.fileDescriptor, EVENT_INPUT) { file, events ->
                if (closed) return@addOnFileDescriptorEventListener 0
                try {
                    check(events == EVENT_INPUT && Os.read(file, count, 0, 8) == 8)
                    // 选技的完成通知在 Update 之后，给本帧的目标高亮留出时间即可。
                    // 其余状态通知可能早于字段写入，仍合并突发事件。
                    cancelRefresh()
                    val version = BattleEvents.version()
                    worker.postDelayed(refresh, if (wheel && BattleEvents.selectionSource(version) != version) 16L else 65L)
                    EVENT_INPUT
                } catch (e: Exception) {
                    fail(e)
                    0
                }
            }
            DdLog.i(app, "battle", "已接入副本、探索交互、扎营、火把及战斗事件")
            worker.post(refresh) // 也覆盖 Activity 在一个回合内重建的情况
        }.onFailure { fail(it) }
    }

    private fun read(version: Int): RaidState {
        val source = reader ?: return RaidState.Outside
        return try {
            val state = source.raidState(version, layout)
            inRaid = state != RaidState.Outside
            if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "event=$version state=${state.javaClass.simpleName}")
            if (wheel && state is BattleSnapshot) state.copy(selectionSource = BattleEvents.selectionSource(version)) else state
        } catch (e: Exception) {
            // 单次短读不能伪装成退出副本，也不能让上一份快照继续可点击。
            Log.w(TAG, "忽略不完整的战斗快照", e)
            if (inRaid) RaidState.Waiting else RaidState.Outside
        }
    }

    /** 按下到抬起之间可能已经换人、召唤或变成尸体；校验失败只刷新，绝不补点。 */
    fun confirm(shown: RaidInput, action: BattleAction, result: (RaidInput?) -> Unit) {
        worker.post {
            if (closed || reader == null) return@post
            val version = BattleEvents.version()
            val state = read(version)
            ui.post {
                if (!closed) {
                    val latest = version == BattleEvents.version()
                    val valid = if (latest) shown.confirmed(state)?.takeIf { it.allows(action) } else null
                    result(valid)
                    if (valid == null && latest) update(state)
                }
            }
        }
    }

    /** 原生触屏切人/移动不一定切换控制器状态。每次抬手只补一次快照，不在 MOVE 中检查。 */
    fun sync(delay: Long = 0L) {
        worker.post {
            if (!closed && reader != null) {
                cancelRefresh()
                worker.postDelayed(refresh, delay)
            }
        }
    }

    private fun fail(e: Throwable) {
        DdLog.e(app, "battle", e)
        ui.post { if (!closed) update(RaidState.Outside) }
        release()
    }

    fun close() {
        closed = true
        worker.post { release() }
    }

    private fun release() {
        cancelRefresh()
        signal?.let {
            worker.looper.queue.removeOnFileDescriptorEventListener(it.fileDescriptor)
            runCatching { it.close() }
        }
        signal = null
        reader = null
        if (installed) BattleEvents.uninstall()
        installed = false
    }

    companion object { private const val TAG = "DdBattle" }
}
