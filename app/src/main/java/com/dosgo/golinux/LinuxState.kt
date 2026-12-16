package com.dosgo.golinux

import android.content.SharedPreferences
import java.util.concurrent.CopyOnWriteArrayList

internal const val KEY_CPU_COUNT = "cpu_count"
internal const val KEY_JIT_MODE = "jit_mode"

internal enum class GuestJit(val label: String) {
    REGION("RegionJIT"),
    BASIC_BLOCK("BasicBlockJIT"),
}

internal fun SharedPreferences.guestJit(): GuestJit {
    val saved = getString(KEY_JIT_MODE, null)
    return GuestJit.entries.firstOrNull { it.label == saved } ?: GuestJit.REGION
}
internal val CPU_OPTIONS = listOf(2, 4, 6)

internal fun SharedPreferences.guestCpuCount(): Int =
    getInt(KEY_CPU_COUNT, 2).takeIf { it in CPU_OPTIONS } ?: 2

/** Process-wide state shared by LinuxService and the Compose UI. */
object LinuxState {
    /** stopped | starting | running | failed */
    @Volatile
    var phase: String = "stopped"

    @Volatile
    var status: String = "已停止"

    @Volatile
    var detail: String = "点击下方按钮启动 Linux 虚拟机"

    @Volatile
    var sshReady: Boolean = false

    /** Guest RAM (MiB) of the current or most recent boot. */
    @Volatile
    var memoryMb: Int = 0

    @Volatile
    var cpuCount: Int = 2

    @Volatile
    internal var jitMode: GuestJit = GuestJit.REGION

    val logLines = CopyOnWriteArrayList<String>()

    fun log(line: String) {
        logLines.add(line)
        while (logLines.size > 200) {
            logLines.removeAt(0)
        }
    }

    fun resetToStopped(detailText: String = "点击下方按钮启动 Linux 虚拟机") {
        phase = "stopped"
        status = "已停止"
        detail = detailText
        sshReady = false
    }
}
