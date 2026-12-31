package moe.ddlauncher

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * 游戏内「手机返回键 = 退出确认」服务。
 *
 * 之前这里是悬浮退出钮（右上角一个小圆钮），现在改成：
 * **按手机返回键 → 弹「退出游戏？」对话框**，确认才退出。
 *
 * 弹窗必须做在**游戏进程里**（游戏跑在 `:nx`），因为返回键事件只发给游戏自己的 Activity。
 * 这个服务只负责在游戏进程活着时，把安装请求送进 `:nx`（[NxPad.installBackDialog]）。
 *
 * 悬浮退出钮已经删掉——手机上直接按返回键更顺手。
 */
object ExitOverlay {

    fun canDraw(ctx: Context): Boolean =
        runCatching { android.provider.Settings.canDrawOverlays(ctx) }.getOrDefault(false)

    fun start(ctx: Context) {
        runCatching {
            val intent = Intent(ctx, ExitOverlayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(intent)
            } else {
                ctx.startService(intent)
            }
        }
    }

    fun stop(ctx: Context) {
        runCatching { ctx.stopService(Intent(ctx, ExitOverlayService::class.java)) }
    }
}

class ExitOverlayService : Service() {

    private val handler = Handler(Looper.getMainLooper())

    /** 返回键弹窗已成功安装到哪个游戏进程 pid（进程重启后要重装）。 */
    private var backInstalledPid = 0
    private var missingSince = 0L
    private var sawGameAlive = false

    private val watch = object : Runnable {
        override fun run() {
            val pids = gamePids()
            if (pids.isEmpty()) {
                // 游戏进程从存活变为退出：触发一次游戏周自动备份漏抓核对（事件驱动，不轮询周数）。
                if (sawGameAlive) {
                    sawGameAlive = false
                    runCatching { WeekAutoBackup.requestCatchUpAsync(applicationContext) }
                }
                // 留一点时间让 logcat 把崩溃前的最后几行吐完，再停掉持续抓日志
                if (missingSince == 0L) missingSince = System.currentTimeMillis()
                if (System.currentTimeMillis() - missingSince > 2500L) {
                    CrashLog.Live.stop()
                    stopSelf()
                    return
                }
                handler.postDelayed(this, 300L)
                return
            }
            missingSince = 0L
            sawGameAlive = true
            val pid = pids.first()
            // 游戏还活着时按 pid 持续抓日志，避免长会话退出后 logcat 缓冲区已经滚掉
            runCatching { CrashLog.Live.start(this@ExitOverlayService, pid) }
            // 手机返回键 → 弹窗问要不要退出游戏（装在游戏进程里，游戏重启要重装）。
            // 只有真正注册成功才记住 pid；Activity 还没建好时继续每 500ms 重试，
            // 不能一次失败就永远不再尝试。
            if (isForeground(pid) && backInstalledPid != pid) {
                runCatching {
                    if (NxPad.installBackDialog(this@ExitOverlayService)) {
                        backInstalledPid = pid
                        DdLog.i(this@ExitOverlayService, "exit", "back dialog ready pid=$pid")
                    }
                }.onFailure { DdLog.e(this@ExitOverlayService, "exit", it) }
            }
            handler.postDelayed(this, 500L)
        }
    }

    private fun isForeground(pid: Int): Boolean {
        val am = getSystemService(ActivityManager::class.java) ?: return false
        return am.runningAppProcesses.orEmpty()
            .firstOrNull { it.pid == pid }
            ?.importance == android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundSafely()
        handler.removeCallbacks(watch)
        handler.postDelayed(watch, 500L)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun startForegroundSafely() {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            val channel = "game_exit"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(channel) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(channel, "游戏运行中", NotificationManager.IMPORTANCE_MIN),
                )
            }
            val notif = Notification.Builder(this, channel)
                .setSmallIcon(android.R.drawable.ic_menu_close_clear_cancel)
                .setContentTitle("Darkest Dungeon 运行中")
                .setContentText("按手机返回键可退出游戏")
                .setOngoing(true)
                .build()
            startForeground(0x6e78, notif)
        }
    }

    private fun gamePids(): List<Int> {
        val am = getSystemService(ActivityManager::class.java) ?: return emptyList()
        val name = "$packageName:nx"
        return am.runningAppProcesses.orEmpty()
            .filter { it.processName == name && it.pid > 0 && it.pid != android.os.Process.myPid() }
            .map { it.pid }
    }
}
