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
import com.dosgo.golinux.mobile.Mobile
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Manual start/stop foreground service (Podroid style).
 *
 * Supports two backends sharing the same ext4 rootfs.img:
 *  - "golinux": go-linux in-process VM (single vCPU, JIT) + host port publish
 *  - "qemu": QEMU TCG VM (multi-vCPU) with raw ext4 virtio-blk + SLIRP hostfwd
 *
 * While running, the foreground notification keeps the VM alive when the app
 * goes to the background.
 */
class LinuxService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var rootDir: File
    private lateinit var dataDir: File
    private lateinit var imageFile: File

    private var busy = false
    private var vmActive = false
    private var destroyed = false

    @Volatile
    private var diskMode = false

    @Volatile
    private var activeBackend = "golinux"

    @Volatile
    private var qemuProcess: Process? = null

    private val syncRunnable = object : Runnable {
        override fun run() {
            if (destroyed) return
            worker.execute {
                try {
                    if (activeBackend == "golinux" && diskMode && vmActive && Mobile.isRunning()) {
                        Mobile.exec("sync")
                    }
                } catch (_: Throwable) {
                }
                if (!destroyed && vmActive) mainHandler.postDelayed(this, SYNC_INTERVAL_MS)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        rootDir = File(filesDir, "golinux").apply { mkdirs() }
        dataDir = File(rootDir, "data").apply { mkdirs() }
        imageFile = File(rootDir, "alpine.img")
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
                if (!busy && !vmActive) {
                    busy = true
                    startMachine()
                } else if (vmActive) {
                    updateNotification("Linux 运行中 · SSH :2222")
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startMachine() {
        LinuxState.phase = "starting"
        LinuxState.status = "正在启动"
        LinuxState.detail = "准备 ext4 根盘并启动 Alpine…"
        LinuxState.sshReady = false
        LinuxState.log(logLine("开始启动 Linux 虚拟机"))
        updateNotification("正在启动 Linux 虚拟机…")

        worker.execute {
            val t0 = System.currentTimeMillis()
            try {
                ensureBundledImage()
                if (Mobile.isRunning()) Mobile.close()
                val prefs = getSharedPreferences(SETTINGS_PREFS, MODE_PRIVATE)
                val backend = prefs.getString(KEY_BACKEND, DEFAULT_BACKEND) ?: DEFAULT_BACKEND
                val memoryMb = prefs.getInt(KEY_MEMORY_MB, DEFAULT_MEMORY_MB)
                val diskGb = prefs.getInt(KEY_DISK_GB, DEFAULT_DISK_GB)
                val qemuCores = prefs.getInt(KEY_QEMU_CORES, DEFAULT_QEMU_CORES)
                if (backend == BACKEND_QEMU) {
                    startQemu(memoryMb, diskGb, qemuCores, t0)
                } else {
                    startGoLinux(memoryMb, diskGb, t0)
                }
            } catch (t: Throwable) {
                busy = false
                vmActive = false
                killQemuProcess()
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
            }
        }
    }

    private fun startGoLinux(memoryMb: Int, diskGb: Int, t0: Long) {
        activeBackend = BACKEND_GOLINUX
        LinuxState.backend = BACKEND_GOLINUX
        LinuxState.cpuCount = 1
        LinuxState.memoryMb = memoryMb
        LinuxState.detail = "正在启动内核与 ext4 根盘…（内存 ${memoryMb} MB，磁盘 ${diskGb} GB）"
        Mobile.startWithOptions(
            dataDir.absolutePath, imageFile.absolutePath, true,
            memoryMb.toLong(), diskGb.toLong(),
        )
        diskMode = Mobile.diskPersistent()
        val notice = try {
            Mobile.takeNotice()
        } catch (_: Throwable) {
            ""
        }
        val bootMs = System.currentTimeMillis() - t0
        LinuxState.phase = "running"
        LinuxState.status = "运行中"
        LinuxState.detail = "启动 ${bootMs}ms · " + if (diskMode) "ext4 持久化根盘" else "内存根盘" +
            if (notice.isNotEmpty()) " · $notice" else ""
        LinuxState.log(logLine("Linux 已启动 (${bootMs}ms, 内存 ${memoryMb} MB, 磁盘 ${diskGb} GB)"))
        if (notice.isNotEmpty()) LinuxState.log(logLine(notice))
        updateNotification("Linux 运行中 · 正在启动 SSH")

        val sshInfo = try {
            Mobile.ensureSSH(SSH_LISTEN)
        } catch (e: Throwable) {
            "SSH 启动失败: ${e.message}"
        }
        if (sshInfo.startsWith("SSH 启动失败")) {
            LinuxState.sshReady = false
            LinuxState.detail = "启动 ${bootMs}ms · SSH 未启动"
            LinuxState.log(logLine(sshInfo))
            updateNotification("Linux 运行中 · SSH 未启动")
        } else {
            LinuxState.sshReady = true
            LinuxState.detail = "启动 ${bootMs}ms · ext4 持久化根盘" +
                (if (notice.isNotEmpty()) " · $notice" else "") + " · SSH 已就绪"
            LinuxState.log(logLine("SSH 已启动: $sshInfo"))
            updateNotification("Linux 运行中 · SSH :2222")
        }
        busy = false
        vmActive = true
        if (diskMode) {
            mainHandler.removeCallbacks(syncRunnable)
            mainHandler.postDelayed(syncRunnable, SYNC_INTERVAL_MS)
        }
    }

    // ---------------------------------------------------------------------
    // QEMU TCG backend
    // ---------------------------------------------------------------------

    private fun startQemu(memoryMb: Int, diskGb: Int, cores: Int, t0: Long) {
        activeBackend = BACKEND_QEMU
        LinuxState.backend = BACKEND_QEMU
        LinuxState.cpuCount = cores
        LinuxState.memoryMb = memoryMb
        LinuxState.detail = "准备 ext4 根盘与 SSH…（内存 ${memoryMb} MB，磁盘 ${diskGb} GB）"
        updateNotification("正在准备 QEMU 根盘…")

        // Reuse go-linux to create/grow rootfs.img and configure sshd (root:golinux),
        // then shut it down and boot the same disk under QEMU.
        val notice = try {
            Mobile.prepareDisk(
                dataDir.absolutePath, imageFile.absolutePath, true,
                memoryMb.toLong(), diskGb.toLong(),
            )
        } catch (t: Throwable) {
            throw RuntimeException("准备根盘失败: ${t.message ?: t.javaClass.simpleName}", t)
        }

        val qemuDir = File(rootDir, "qemu").apply { mkdirs() }
        val kernel = File(qemuDir, "vmlinuz-virt")
        val initrd = File(qemuDir, "initrd.img")
        copyAssetIfChanged("qemu/vmlinuz-virt", kernel)
        copyAssetIfChanged("qemu/initrd.img", initrd)

        val nativeDir = File(applicationInfo.nativeLibraryDir)
        val qemuExe = File(nativeDir, "libqemu-system-aarch64.so")
        if (!qemuExe.exists()) {
            throw RuntimeException("QEMU 二进制不存在: ${qemuExe.absolutePath}")
        }
        val rootfs = File(dataDir, "rootfs.img")
        if (!rootfs.exists()) throw RuntimeException("根盘文件不存在: ${rootfs.absolutePath}")

        killQemuProcess()
        LinuxState.detail = "正在启动 QEMU TCG（${cores} vCPU，内存 ${memoryMb} MB）…"
        updateNotification("QEMU 正在启动…")

        val consoleLog = File(qemuDir, "console.log")
        val qemuLog = File(qemuDir, "qemu.log")
        val tbSize = if (memoryMb >= 2048) 512 else 256
        val cmd = listOf(
            qemuExe.absolutePath,
            "-M", "virt,gic-version=3",
            "-cpu", "max,pauth-impdef=on",
            "-accel", "tcg,thread=multi,tb-size=$tbSize",
            "-smp", cores.toString(),
            "-m", memoryMb.toString(),
            "-kernel", kernel.absolutePath,
            "-initrd", initrd.absolutePath,
            "-append", "console=ttyAMA0 mitigations=off",
            "-object", "iothread,id=iothread0",
            "-device", "virtio-blk-pci,drive=drive0,num-queues=$cores,iothread=iothread0",
            "-drive", "file=${rootfs.absolutePath},if=none,id=drive0,format=raw,cache=writeback,aio=threads,discard=unmap,detect-zeroes=unmap",
            "-fsdev", "local,id=fs0,path=${dataDir.absolutePath},security_model=none",
            "-device", "virtio-9p-pci,fsdev=fs0,mount_tag=hostdata",
            "-netdev", "user,id=net0,ipv6=off,hostfwd=tcp::2222-:22",
            "-device", "virtio-net-pci,netdev=net0,romfile=",
            "-display", "none",
            "-monitor", "none",
            "-serial", "file:${consoleLog.absolutePath}",
        )
        try {
            qemuLog.writeText("")
            consoleLog.writeText("")
        } catch (_: Throwable) {
        }
        val pb = ProcessBuilder(cmd).directory(filesDir)
        pb.environment()["LD_LIBRARY_PATH"] = "${nativeDir.absolutePath}:${filesDir.absolutePath}"
        pb.redirectErrorStream(true)
        pb.redirectOutput(qemuLog)
        val proc = pb.start()
        qemuProcess = proc
        val qemuPid = processPid(proc)
        LinuxState.log(
            logLine("QEMU 已启动 (pid $qemuPid, ${cores} vCPU, ${memoryMb} MB, 磁盘 ${diskGb} GB)")
        )
        if (notice.isNotEmpty()) LinuxState.log(logLine(notice))

        val ready = waitForSshBanner(proc, consoleLog, 90_000L)
        val panic = consolePanic(consoleLog)
        if (!proc.isAlive || (panic.isNotEmpty() && !ready)) {
            val tail = if (panic.isNotEmpty()) panic else qemuLogTail(qemuLog)
            throw RuntimeException("QEMU 启动失败${if (tail.isNotEmpty()) ": $tail" else ""}")
        }
        val bootMs = System.currentTimeMillis() - t0
        val backendNote = "QEMU TCG · ${cores} vCPU · 内存 ${memoryMb} MB"
        LinuxState.phase = "running"
        LinuxState.status = "运行中"
        LinuxState.sshReady = ready
        LinuxState.detail = "启动 ${bootMs}ms · $backendNote" +
            (if (notice.isNotEmpty()) " · $notice" else "") +
            if (ready) " · SSH 已就绪" else " · SSH 启动中"
        LinuxState.log(logLine("QEMU 已就绪 (${bootMs}ms, 内存 ${memoryMb} MB, 磁盘 ${diskGb} GB)"))
        if (notice.isNotEmpty()) LinuxState.log(logLine(notice))
        updateNotification("QEMU 运行中 · SSH :2222")
        busy = false
        vmActive = true
        diskMode = false

        // Watch for unexpected exit.
        Thread {
            val code = try {
                proc.waitFor()
            } catch (_: Throwable) {
                -1
            }
            if (qemuProcess === proc && vmActive && !destroyed && code != 0) {
                val tail = qemuLogTail(qemuLog)
                LinuxState.phase = "failed"
                LinuxState.status = "QEMU 已退出"
                LinuxState.detail = "QEMU 退出码 $code" + if (tail.isNotEmpty()) " · $tail" else ""
                LinuxState.sshReady = false
                LinuxState.log(logLine("QEMU 已退出 (code=$code)"))
                updateNotification("QEMU 已退出")
                vmActive = false
            }
        }.apply { isDaemon = true }.start()

        if (!ready) {
            Thread {
                val ok = waitForSshBanner(proc, consoleLog, 60_000L)
                if (ok && qemuProcess === proc && vmActive) {
                    LinuxState.sshReady = true
                    if (LinuxState.detail.contains(" · SSH 启动中")) {
                        LinuxState.detail = LinuxState.detail.replace(" · SSH 启动中", " · SSH 已就绪")
                    }
                    LinuxState.log(logLine("QEMU SSH 已就绪"))
                }
            }.apply { isDaemon = true }.start()
        }
    }

    private fun processPid(proc: Process): Long {
        // java.lang.Process.pid() is not in the Android SDK stubs; the runtime
        // implementation has a private pid field.
        return try {
            val f = proc.javaClass.getDeclaredField("pid")
            f.isAccessible = true
            (f.get(proc) as Number).toLong()
        } catch (_: Throwable) {
            -1L
        }
    }

    private fun waitForSshBanner(proc: Process, consoleLog: File, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive) return false
            if (consolePanic(consoleLog).isNotEmpty()) return false
            try {
                Socket().use { s ->
                    s.connect(InetSocketAddress("127.0.0.1", 2222), 300)
                    s.soTimeout = 800
                    val buf = ByteArray(8)
                    val n = s.getInputStream().read(buf)
                    if (n > 0 && String(buf, 0, n, Charsets.US_ASCII).startsWith("SSH-")) {
                        return true
                    }
                }
            } catch (_: Throwable) {
            }
            try {
                Thread.sleep(300)
            } catch (_: InterruptedException) {
                return false
            }
        }
        return false
    }

    private fun consolePanic(file: File): String = try {
        file.useLines { lines ->
            lines.firstOrNull {
                it.contains("Kernel panic") || it.contains("Attempted to kill init") ||
                    it.contains("mount overlay failed") || it.contains("mount disk failed")
            }?.trim() ?: ""
        }
    } catch (_: Throwable) {
        ""
    }

    private fun qemuLogTail(file: File): String = try {
        file.readLines().takeLast(3).joinToString(" | ").trim().take(240)
    } catch (_: Throwable) {
        ""
    }

    private fun copyAssetIfChanged(assetName: String, dest: File) {
        val assetLen = try {
            assets.openFd(assetName).use { it.length }
        } catch (_: Throwable) {
            -1L
        }
        if (dest.exists() && (assetLen < 0 || dest.length() == assetLen)) return
        assets.open(assetName).use { input ->
            dest.outputStream().use { out -> input.copyTo(out) }
        }
    }

    private fun killQemuProcess() {
        val p = qemuProcess ?: return
        qemuProcess = null
        try {
            p.destroy()
        } catch (_: Throwable) {
        }
        try {
            if (!p.waitFor(2, TimeUnit.SECONDS)) {
                p.destroyForcibly()
                p.waitFor(1, TimeUnit.SECONDS)
            }
        } catch (_: Throwable) {
            try {
                p.destroyForcibly()
            } catch (_: Throwable) {
            }
        }
    }

    private fun ensureBundledImage() {
        if (imageFile.exists() && imageFile.length() > 0) return
        try {
            assets.open("alpine.img").use { input ->
                imageFile.outputStream().use { out -> input.copyTo(out) }
            }
        } catch (t: Throwable) {
            LinuxState.log(logLine("读取 alpine.img 失败: ${t.message}"))
        }
    }

    private fun stopVmInternal() {
        mainHandler.removeCallbacks(syncRunnable)
        vmActive = false
        busy = false
        killQemuProcess()
        try {
            if (Mobile.isRunning()) {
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
        LinuxState.resetToStopped()
        LinuxState.log(logLine("虚拟机已停止"))
        mainHandler.post {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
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
        killQemuProcess()
        worker.execute {
            try {
                if (Mobile.isRunning()) {
                    try {
                        Mobile.exec("sync")
                    } catch (_: Throwable) {
                    }
                    Mobile.close()
                }
            } catch (_: Throwable) {
            }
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
        private const val SSH_LISTEN = "0.0.0.0:2222"
        private const val SYNC_INTERVAL_MS = 5_000L
        private const val SETTINGS_PREFS = "golinux_settings"
        private const val KEY_MEMORY_MB = "memory_mb"
        private const val DEFAULT_MEMORY_MB = 1024
        private const val KEY_DISK_GB = "disk_gb"
        private const val DEFAULT_DISK_GB = 2
        private const val KEY_BACKEND = "backend"
        private const val DEFAULT_BACKEND = "golinux"
        private const val KEY_QEMU_CORES = "qemu_cores"
        private const val DEFAULT_QEMU_CORES = 4
        private const val BACKEND_GOLINUX = "golinux"
        private const val BACKEND_QEMU = "qemu"
    }
}
