package com.dosgo.golinux

import android.content.SharedPreferences
import java.util.concurrent.CopyOnWriteArrayList

internal const val KEY_CPU_COUNT = "cpu_count"
internal const val KEY_JIT_MODE = "jit_mode"
internal const val KEY_GUEST_DISTRO = "guest_distro"
internal const val KEY_BACKEND = "backend"

internal enum class Backend(val label: String, val summary: String) {
    GOLINUX("go-linux", "BasicBlockJIT · 可运行 wasm 内核与 arm64 用户态"),
    GVX("gvx", "gVisor Sentry + systrap · 原生 arm64 ELF64 性能"),
}

internal fun SharedPreferences.guestBackend(): Backend {
    val saved = getString(KEY_BACKEND, null)
    return Backend.entries.firstOrNull { it.name == saved } ?: Backend.GOLINUX
}

internal enum class GuestJit(val label: String) {
    BASIC_BLOCK("BasicBlockJIT"),
}

internal fun SharedPreferences.guestJit(): GuestJit {
    val saved = getString(KEY_JIT_MODE, null)
    return GuestJit.entries.firstOrNull { it.label == saved } ?: GuestJit.BASIC_BLOCK
}
internal val CPU_OPTIONS = listOf(2, 4, 6)

internal fun SharedPreferences.guestCpuCount(): Int =
    getInt(KEY_CPU_COUNT, 2).takeIf { it in CPU_OPTIONS } ?: 2

/**
 * Base distribution image bundled in the APK. Each distribution uses its own
 * ext4 root disk file (and its own image file), so switching keeps both the
 * Alpine and the glibc root disks intact.
 */
internal enum class GuestDistro(
    val id: String,
    val title: String,
    val tag: String,
    val summary: String,
    val asset: String,
    val imageFile: String,
    val rootDisk: String,
    val gvxAsset: String,
    val gvxVolume: String,
) {
    ALPINE(
        id = "alpine",
        title = "Alpine 3.22.8",
        tag = "musl",
        summary = "musl libc · 体积最小（默认）",
        asset = "alpine.img",
        imageFile = "alpine-e2fsprogs.img",
        rootDisk = "rootfs.img",
        gvxAsset = "gvx-alpine-oci.tar",
        gvxVolume = "golinux-alpine",
    ),
    DEBIAN(
        id = "debian",
        title = "Debian 13",
        tag = "glibc",
        summary = "glibc 2.41 · 直接运行官方 glibc 程序（如 code-server）",
        asset = "debian.img.gz",
        imageFile = "debian-e2fsprogs.img",
        rootDisk = "rootfs-debian.img",
        gvxAsset = "gvx-debian-oci.tar",
        gvxVolume = "golinux-debian",
    ),
}

internal fun SharedPreferences.guestDistro(): GuestDistro {
    val saved = getString(KEY_GUEST_DISTRO, null)
    return GuestDistro.entries.firstOrNull { it.id == saved } ?: GuestDistro.ALPINE
}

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
    internal var jitMode: GuestJit = GuestJit.BASIC_BLOCK

    @Volatile
    internal var distro: GuestDistro = GuestDistro.ALPINE

    @Volatile
    internal var backend: Backend = Backend.GOLINUX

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
