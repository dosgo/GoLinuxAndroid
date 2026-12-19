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
import java.io.File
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

    private var busy = false
    private var vmActive = false
    private var destroyed = false

    @Volatile
    private var diskMode = false

    private val syncRunnable = object : Runnable {
        override fun run() {
            if (destroyed) return
            worker.execute {
                try {
                    if (diskMode && vmActive && Mobile.isRunning()) Mobile.exec("sync")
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
                    updateNotification(runningNotification())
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
        imageFile = File(rootDir, distro.imageFile)
        LinuxState.memoryMb = memoryMb
        LinuxState.cpuCount = cpuCount
        LinuxState.jitMode = jitMode
        LinuxState.distro = distro
        LinuxState.phase = "starting"
        LinuxState.status = "正在启动"
        LinuxState.detail = "准备 ext4 根盘并启动 ${distro.title}…"
        LinuxState.sshReady = false
        LinuxState.log(logLine("开始启动 Linux 虚拟机（${distro.title}）"))
        updateNotification("正在启动 Linux 虚拟机…")

        worker.execute {
            val t0 = System.currentTimeMillis()
            try {
                ensureBundledImage(distro)
                if (Mobile.isRunning()) Mobile.close()
                LinuxState.detail = "正在启动内核与 ext4 根盘…（内存 ${memoryMb} MB，磁盘 ${diskGb} GB）"
                Mobile.startWithJITOptions(
                    dataDir.absolutePath, imageFile.absolutePath, true,
                    memoryMb.toLong(), diskGb.toLong(), cpuCount.toLong(), jitMode.label,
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
                LinuxState.detail = "启动 ${bootMs}ms · ${distro.title} · " + if (diskMode) "ext4 持久化根盘" else "内存根盘" +
                    if (notice.isNotEmpty()) " · $notice" else ""
                LinuxState.log(logLine("Linux 已启动 (${bootMs}ms, $cpuCount vCPU, ${jitMode.label}, 内存 ${memoryMb} MB, 磁盘 ${diskGb} GB, ${distro.title})"))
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
                    updateNotification(runningNotification())
                }
                busy = false
                vmActive = true
                if (diskMode) {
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

    private fun stopVmInternal() {
        mainHandler.removeCallbacks(syncRunnable)
        vmActive = false
        busy = false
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

    private fun runningNotification(): String {
        val ip = localIpv4()
        return if (ip != null) "Linux 运行中 · SSH root@$ip:2224" else "Linux 运行中 · SSH :2224"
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
        private const val SSH_LISTEN = "0.0.0.0:2224"
        private const val SYNC_INTERVAL_MS = 5_000L
        private const val SETTINGS_PREFS = "golinux_settings"
        private const val KEY_MEMORY_MB = "memory_mb"
        private const val DEFAULT_MEMORY_MB = 1024
        private const val KEY_DISK_GB = "disk_gb"
        private const val DEFAULT_DISK_GB = 2
    }
}
