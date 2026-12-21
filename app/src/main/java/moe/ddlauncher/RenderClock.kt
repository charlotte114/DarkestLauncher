package moe.ddlauncher

/** 按 VSYNC 的单调时钟选帧。保留小幅相位误差，避免 59.94 Hz 下每隔几帧就额外跳帧。 */
internal class RenderClock(fps: Int) {
    private val period = 1_000_000_000L / fps
    // 2 ms 小于 240 Hz 的一个刷新周期，避免 120 Hz 面板上的 30 FPS 提前一拍。
    private val tolerance = minOf(period / 8, 2_000_000L)
    private var next = 0L

    fun due(now: Long): Boolean {
        if (next - now > tolerance) return false
        // 长时间没有新画面时丢弃欠帧，恢复后不连发。
        next = if (next == 0L || now - next >= period) now + period else next + period
        return true
    }
}
