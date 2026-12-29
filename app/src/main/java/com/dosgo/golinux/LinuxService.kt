package com.dosgo.golinux

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.AtomicFile
import com.dosgo.golinux.mobile.Mobile
import dev.gfire.gvx.Gvx
import java.io.File
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Manual start/stop foreground service (Podroid style).
 *
 * ACTION_START boots the go-linux machine (ext4 root disk, SMP and the selected JIT) and
 * automatically starts sshd + publishes guest 22 on phone 0.0.0.0:2224.
 * ACTION_STOP syncs and closes the VM. While running, the foreground
 * notification keeps the VM alive when the app goes to the background.
 */
class LinuxService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var rootDir: File
    private lateinit var dataDir: File
    private lateinit var imageFile: File

    /** Shared ext4lite root disk used by both go-linux and gvx. */
    private lateinit var sharedDiskFile: File

    private var busy = false
    private var vmActive = false
    private var destroyed = false
    private var gvxProcess: Process? = null

    @Volatile
    private var runningBackend: Backend? = null

    @Volatile
    private var diskMode = false

    private val syncRunnable = object : Runnable {
        override fun run() {
            if (destroyed) return
            worker.execute {
                try {
                    if (diskMode && vmActive && runningBackend == Backend.GOLINUX && Mobile.isRunning()) {
                        Mobile.syncDisk()
                    }
                } catch (_: Throwable) {
                }
                if (!destroyed && vmActive && runningBackend == Backend.GOLINUX) {
                    mainHandler.postDelayed(this, SYNC_INTERVAL_MS)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        rootDir = File(filesDir, "golinux").apply { mkdirs() }
        dataDir = File(rootDir, "data").apply { mkdirs() }
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                mainHandler.removeCallbacks(syncRunnable)
                worker.execute { stopVmInternal() }
            }
            else -> {
                startForeground(NOTIFY_ID, buildNotification("Linux 正在启动…"))
                val wantedBackend = getSharedPreferences(SETTINGS_PREFS, MODE_PRIVATE).guestBackend()
                if (!busy && !vmActive) {
                    busy = true
                    startMachine()
                } else if (vmActive) {
                    if (runningBackend != wantedBackend) {
                        busy = true
                        worker.execute {
                            stopVmInternal(stopService = false)
                            startMachine()
                        }
                    } else {
                        updateNotification(runningNotification())
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startMachine() {
        val prefs = getSharedPreferences(SETTINGS_PREFS, MODE_PRIVATE)
        val memoryMb = prefs.getInt(KEY_MEMORY_MB, DEFAULT_MEMORY_MB)
        val diskGb = prefs.getInt(KEY_DISK_GB, DEFAULT_DISK_GB)
        val cpuCount = prefs.guestCpuCount()
        val jitMode = prefs.guestJit()
        val distro = prefs.guestDistro()
        val backend = prefs.guestBackend()
        imageFile = File(rootDir, distro.imageFile)
        // go-linux keeps its writable root overlay at <rootDir>/disks/<distro.rootDisk>.
        // gvx mounts the very same file as its -rootfs-volume, so installed packages
        // and user files survive backend switches.
        sharedDiskFile = File(File(rootDir, "disks"), distro.rootDisk)
        LinuxState.memoryMb = memoryMb
        LinuxState.cpuCount = cpuCount
        LinuxState.jitMode = jitMode
        LinuxState.distro = distro
        LinuxState.backend = backend
        LinuxState.phase = "starting"
        LinuxState.status = "正在启动"
        LinuxState.detail = "准备 ${distro.title} 独立根盘并启动 ${backend.label}…"
        LinuxState.sshReady = false
        LinuxState.log(logLine("开始启动 Linux 虚拟机（${backend.label} · ${distro.title}）"))
        updateNotification("正在启动 Linux 虚拟机（${backend.label}）")

        worker.execute {
            val t0 = System.currentTimeMillis()
            try {
                // Flipping the superblock bit is safe only when no backend holds the disk.
                awaitBackendStopped()
                val sharedDisk = ensureSharedDisk(distro)
                val probe = Ext4InlineGuard.probe(sharedDisk)
                val wantInline = backend == Backend.GVX
                if (probe.needsFsck) {
                    LinuxState.log(logLine("警告: 共享盘 ${sharedDisk.name} 上次非正常卸载，建议先执行 e2fsck"))
                }
                val flipped = Ext4InlineGuard.ensure(sharedDisk, wantInline)
                LinuxState.log(logLine("共享盘 ${sharedDisk.name}: inline_data=${probe.inlineData} → $wantInline" +
                    if (flipped) "（已翻转）" else "（无需翻转）"))

                var notice = ""
                var sshInfo = ""
                var persistent = true
                if (backend == Backend.GVX) {
                    LinuxState.detail = "正在启动 gvx 沙箱与共享 ext4lite 卷…（内存 ${memoryMb} MB，${cpuCount} vCPU）"
                    sshInfo = bootGvx(distro, memoryMb, cpuCount, sharedDisk)
                    persistent = true
                } else {
                    ensureBundledImage(distro)
                    if (Mobile.isRunning()) Mobile.close()
                    LinuxState.detail = "正在启动内核与 ext4 根盘…（内存 ${memoryMb} MB，磁盘 ${diskGb} GB）"
                    Mobile.startWithJITOptions(
                        dataDir.absolutePath, imageFile.absolutePath, true,
                        memoryMb.toLong(), diskGb.toLong(), cpuCount.toLong(), jitMode.label,
                    )
                    persistent = Mobile.diskPersistent()
                    notice = try {
                        Mobile.takeNotice()
                    } catch (_: Throwable) {
                        ""
                    }
                    runningBackend = Backend.GOLINUX
                    sshInfo = try {
                        Mobile.ensureSSH(SSH_LISTEN)
                    } catch (e: Throwable) {
                        "SSH 启动失败: ${e.message}"
                    }
                }
                diskMode = persistent
                val bootMs = System.currentTimeMillis() - t0
                val diskLabel = when (backend) {
                    Backend.GVX -> "ext4lite 持久卷"
                    Backend.GOLINUX -> if (persistent) "ext4 持久化根盘" else "内存根盘"
                }
                LinuxState.phase = "running"
                LinuxState.status = "运行中"
                LinuxState.log(logLine("Linux 已启动 (${bootMs}ms, ${backend.label}, $cpuCount vCPU, 内存 ${memoryMb} MB, 磁盘 ${diskGb} GB, ${distro.title}, $diskLabel)"))
                if (notice.isNotEmpty()) LinuxState.log(logLine(notice))
                if (sshInfo.startsWith("SSH 启动失败")) {
                    LinuxState.sshReady = false
                    LinuxState.detail = "启动 ${bootMs}ms · $diskLabel · SSH 未启动"
                    LinuxState.log(logLine(sshInfo))
                    updateNotification("Linux 运行中 · SSH 未启动")
                } else {
                    LinuxState.sshReady = true
                    LinuxState.detail = "启动 ${bootMs}ms · $diskLabel · SSH 已就绪"
                    LinuxState.log(logLine(if (backend == Backend.GVX) "SSH 已就绪: root@*:2224（${sharedDiskFile.name}）" else "SSH 已启动: $sshInfo"))
                    updateNotification(runningNotification())
                }
                busy = false
                vmActive = true
                if (backend == Backend.GOLINUX && diskMode) {
                    mainHandler.removeCallbacks(syncRunnable)
                    mainHandler.postDelayed(syncRunnable, SYNC_INTERVAL_MS)
                }
            } catch (t: Throwable) {
                busy = false
                vmActive = false
                LinuxState.phase = "failed"
                LinuxState.status = "启动失败"
                LinuxState.detail = t.message ?: t.javaClass.simpleName
                LinuxState.sshReady = false
                LinuxState.log(logLine("启动失败: ${t.message ?: t}"))
                updateNotification("Linux 启动失败")
                try {
                    if (Mobile.isRunning()) Mobile.close()
                } catch (_: Throwable) {
                }
                gvxProcess?.destroyForcibly()
                gvxProcess = null
                runningBackend = null
            }
        }
    }

    private fun ensureGvxImage(distro: GuestDistro): File {
        val out = File(File(rootDir, "gvx"), distro.gvxAsset)
        if (out.exists() && out.length() > 0) return out
        out.parentFile?.mkdirs()
        val tmp = File(out.parentFile, out.name + ".tmp")
        try {
            assets.open(distro.gvxAsset).use { input ->
                FileOutputStream(tmp).use { output -> input.copyTo(output) }
            }
            if (!tmp.renameTo(out)) throw IllegalStateException("无法写入 ${distro.gvxAsset}")
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
        return out
    }

    /**
     * Ensures the shared root disk exists in GVXIP-002 ext4lite geometry.
     * gvx formats an empty file into that profile on first open; go-linux can
     * then mount the same file (with inline_data cleared) as its ext4 root overlay.
     */
    private fun ensureSharedDisk(distro: GuestDistro): File {
        val disk = sharedDiskFile
        disk.parentFile?.mkdirs()
        if (disk.exists() && disk.length() == 0L) {
            disk.delete()
        }
        if (disk.exists() && disk.length() > 0) {
            val probe = runCatching { Ext4InlineGuard.probe(disk) }.getOrNull()
            if (probe?.isGvxProfile == true) return disk
            // Legacy ext4 disk from an older build: keep it, do not silently destroy data.
            val backup = File(disk.parentFile, "${disk.name}.legacy-${System.currentTimeMillis()}")
            if (!disk.renameTo(backup)) {
                throw IllegalStateException("旧共享盘格式不兼容且无法备份: ${disk.name}")
            }
            LinuxState.log(logLine("旧格式根盘已备份为 ${backup.name}，将重建 GVXIP-002 共享盘（旧数据未自动迁移）"))
        }
        LinuxState.detail = "正在初始化共享 ext4lite 根盘…"
        val oci = ensureGvxImage(distro)
        if (!disk.exists() && !disk.createNewFile()) {
            throw IllegalStateException("无法创建共享盘: ${disk.absolutePath}")
        }
        val proc = Gvx.start(this, listOf(
            "run",
            "-rootfs-volume", disk.absolutePath,
            "-image", oci.absolutePath,
            "/bin/true",
        ))
        if (!proc.waitFor(120, TimeUnit.SECONDS)) {
            proc.destroyForcibly()
            throw IllegalStateException("共享盘格式化超时")
        }
        if (proc.exitValue() != 0) {
            throw IllegalStateException("共享盘格式化失败（code=${proc.exitValue()}）")
        }
        val probe = Ext4InlineGuard.probe(disk)
        if (!probe.isGvxProfile) {
            throw IllegalStateException("共享盘格式化后仍不是 GVXIP-002（incompat=0x${probe.incompat.toString(16)}）")
        }
        LinuxState.log(logLine("已创建共享 ext4lite 根盘 ${disk.name}（GVXIP-002）"))
        return disk
    }

    /** Waits until any previously running backend has fully released the disk. */
    private fun awaitBackendStopped() {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            val gvxAlive = gvxProcess?.isAlive == true
            val goAlive = runCatching { Mobile.isRunning() }.getOrDefault(false)
            if (!gvxAlive && !goAlive) {
                // 首次启动时共享盘还不存在，无需等待。
                if (!sharedDiskFile.exists()) return
                // go-linux 的 Mobile.close() 可能在返回后仍异步写回 superblock；
                // 等两次 probe 一致再翻位，避免刚写入的 feature 位被收尾写覆盖。
                val p1 = runCatching { Ext4InlineGuard.probe(sharedDiskFile) }.getOrNull()
                Thread.sleep(150)
                val p2 = runCatching { Ext4InlineGuard.probe(sharedDiskFile) }.getOrNull()
                if (p1 != null && p2 != null && p1.incompat == p2.incompat) return
                continue
            }
            Thread.sleep(100)
        }
        throw IllegalStateException("旧后端未完全退出，拒绝翻转共享盘 feature 位")
    }

    /** Starts gvx on the shared ext4lite root disk; returns an SSH status line. */
    private fun bootGvx(distro: GuestDistro, memoryMb: Int, cpuCount: Int, sharedDisk: File): String {
        val oci = ensureGvxImage(distro)
        // Control socket used by the embedded terminal (librungvx exec -it).
        val ctrlSock = File(rootDir, "gvx-ctrl.sock")
        val args = listOf(
            "run",
            "-S", ctrlSock.absolutePath,
            "--allow-bind-attach",
            "-m", "${memoryMb}m",
            "--cpus", cpuCount.toString(),
            "-p", "0.0.0.0:2224:22",
            "-rootfs-volume", sharedDisk.absolutePath,
            "-image", oci.absolutePath,
            "/usr/sbin/sshd", "-D", "-e",
        )
        var attempt = 1
        while (true) {
            runCatching { ctrlSock.delete() }
            // 启动前再确认一次 feature 位（幂等）：旧后端收尾写回可能覆盖主逻辑里刚写的位。
            try {
                Ext4InlineGuard.ensure(sharedDisk, true)
            } catch (t: Throwable) {
                if (attempt >= GVX_BOOT_ATTEMPTS) throw t
                LinuxState.log(logLine("gvx 启动前翻转共享盘失败（第 $attempt 次），重试: ${t.message ?: t}"))
                attempt++
                Thread.sleep(300)
                continue
            }
            val proc = Gvx.start(this, args)
            gvxProcess = proc
            runningBackend = Backend.GVX
            val deadline = System.currentTimeMillis() + 45_000L
            try {
                while (System.currentTimeMillis() < deadline) {
                    if (!proc.isAlive) throw IllegalStateException("gvx 进程提前退出（code=${proc.exitValue()}）")
                    try {
                        Socket().use { sock ->
                            sock.connect(InetSocketAddress("127.0.0.1", 2224), 300)
                            return "SSH 已就绪: root@*:2224"
                        }
                    } catch (_: Throwable) {
                        Thread.sleep(300)
                    }
                }
                return "SSH 启动失败: 等待 2224 端口超时"
            } catch (t: Throwable) {
                // go-linux 的 Close() 是直接停止 VM（不做 guest umount），盘会停在
                // RECOVER=1 且有未回放 journal 的状态；gvx 首次挂载回放 journal 时会把
                // superblock 恢复成旧值并退出。此时盘已被改回 0xd6，重新置位再启动即可，
                // 所以进程提前退出（任意退出码）都重试。
                if (attempt < GVX_BOOT_ATTEMPTS && !proc.isAlive) {
                    LinuxState.log(logLine("gvx 第 $attempt 次启动失败（${t.message ?: t}），重新置位后重试"))
                    attempt++
                    gvxProcess = null
                    Thread.sleep(300)
                    continue
                }
                throw t
            }
        }
    }

    private fun ensureBundledImage(distro: GuestDistro) {
        if (imageFile.exists() && imageFile.length() > 0) return
        val image = AtomicFile(imageFile)
        // debian.img.gz is stored compressed in git; AGP inflates .gz assets
        // during merge, so the APK usually carries it as debian.img already.
        val available = assets.list("")?.toHashSet() ?: HashSet()
        val assetName = when {
            distro.asset in available -> distro.asset
            distro.asset.endsWith(".gz") && distro.asset.removeSuffix(".gz") in available -> distro.asset.removeSuffix(".gz")
            else -> distro.asset
        }
        val raw = assets.open(assetName)
        val input = if (assetName.endsWith(".gz")) GZIPInputStream(raw) else raw
        input.use { stream ->
            val output = image.startWrite()
            try {
                stream.copyTo(output)
                image.finishWrite(output)
            } catch (t: Throwable) {
                image.failWrite(output)
                throw t
            }
        }
    }

    private fun stopVmInternal(stopService: Boolean = true) {
        mainHandler.removeCallbacks(syncRunnable)
        vmActive = false
        busy = false
        try {
            if (runningBackend == Backend.GVX) {
                gvxProcess?.let { proc ->
                    proc.destroy()
                    try {
                        if (!proc.waitFor(3, TimeUnit.SECONDS)) {
                            proc.destroyForcibly()
                            proc.waitFor(2, TimeUnit.SECONDS)
                        }
                    } catch (_: Throwable) {
                        proc.destroyForcibly()
                    }
                }
                gvxProcess = null
            } else if (Mobile.isRunning()) {
                try {
                    Mobile.exec("sync")
                } catch (_: Throwable) {
                }
                Mobile.close()
            }
        } catch (t: Throwable) {
            LinuxState.log(logLine("停止时出错: ${t.message ?: t.javaClass.simpleName}"))
        }
        diskMode = false
        runningBackend = null
        LinuxState.resetToStopped()
        LinuxState.log(logLine("虚拟机已停止"))
        if (stopService) {
            mainHandler.post {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun runningNotification(): String {
        val ip = localIpv4()
        val addr = if (ip != null) "root@$ip:2224" else ":2224"
        return "Linux 运行中 (${LinuxState.backend.label}) · SSH $addr"
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(CHANNEL_ID, "GoLinux 虚拟机", NotificationManager.IMPORTANCE_LOW)
        ch.description = "Linux VM and SSH server status"
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, LinuxService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("GoLinux")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(0, "停止", stop)
            .build()
    }

    private fun updateNotification(text: String) {
        mainHandler.post {
            getSystemService(NotificationManager::class.java).notify(NOTIFY_ID, buildNotification(text))
        }
    }

    private fun logLine(msg: String): String = "[${time()}] $msg"

    private fun time(): String =
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        destroyed = true
        mainHandler.removeCallbacksAndMessages(null)
        worker.execute {
            stopVmInternal(stopService = false)
        }
        worker.shutdown()
        if (vmActive) {
            LinuxState.resetToStopped("服务已结束")
        }
        vmActive = false
        busy = false
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.dosgo.golinux.START"
        const val ACTION_STOP = "com.dosgo.golinux.STOP"
        private const val CHANNEL_ID = "golinux"
        private const val NOTIFY_ID = 1001
        private const val SSH_LISTEN = "0.0.0.0:2224"
        private const val SYNC_INTERVAL_MS = 5_000L
        private const val GVX_BOOT_ATTEMPTS = 3
        private const val SETTINGS_PREFS = "golinux_settings"
        private const val KEY_MEMORY_MB = "memory_mb"
        private const val DEFAULT_MEMORY_MB = 1024
        private const val KEY_DISK_GB = "disk_gb"
        private const val DEFAULT_DISK_GB = 2
    }
}
