package com.dosgo.golinux

import java.util.concurrent.CopyOnWriteArrayList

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

    /** Active backend: "golinux" or "qemu". */
    @Volatile
    var backend: String = "golinux"

    /** vCPU count of the running VM (1 for golinux, configured cores for qemu). */
    @Volatile
    var cpuCount: Int = 1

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
