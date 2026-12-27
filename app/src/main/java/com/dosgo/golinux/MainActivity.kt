package com.dosgo.golinux

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.system.Os
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { GoLinuxApp() }
    }
}

// ---------------------------------------------------------------------------
// Theme
// ---------------------------------------------------------------------------

private val LightColors = lightColorScheme(
    primary = Color(0xFF1E8E4E),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC6F2D4),
    onPrimaryContainer = Color(0xFF052F16),
    secondary = Color(0xFF4F6353),
    secondaryContainer = Color(0xFFD2E8D4),
    onSecondaryContainer = Color(0xFF0D1F12),
    tertiary = Color(0xFF3B6470),
    background = Color(0xFFF5F8F4),
    onBackground = Color(0xFF171D18),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF171D18),
    surfaceVariant = Color(0xFFE6ECE4),
    onSurfaceVariant = Color(0xFF434A43),
    outline = Color(0xFF737A73),
    outlineVariant = Color(0xFFC3CAC2),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8AD6A1),
    onPrimary = Color(0xFF00391B),
    primaryContainer = Color(0xFF1B5E33),
    onPrimaryContainer = Color(0xFFA6F2BB),
    secondary = Color(0xFFB6CCB9),
    secondaryContainer = Color(0xFF374B3B),
    onSecondaryContainer = Color(0xFFD2E8D4),
    tertiary = Color(0xFFA3CDDB),
    background = Color(0xFF0F1510),
    onBackground = Color(0xFFDFE4DD),
    surface = Color(0xFF151B15),
    onSurface = Color(0xFFDFE4DD),
    surfaceVariant = Color(0xFF242B24),
    onSurfaceVariant = Color(0xFFC3CAC2),
    outline = Color(0xFF8D948C),
    outlineVariant = Color(0xFF3E463F),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
)

@Composable
private fun GoLinuxTheme(darkTheme: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}

// ---------------------------------------------------------------------------
// State
// ---------------------------------------------------------------------------

internal data class UiState(
    val phase: String,
    val status: String,
    val detail: String,
    val sshReady: Boolean,
    val logs: List<String>,
    val rootfsUsedMb: Double,
    val rootfsTotalGb: Double,
    val memoryMb: Int,
    val cpuCount: Int,
    val jitMode: GuestJit,
    val distro: GuestDistro,
    val backend: Backend,
    val ipAddress: String?,
)

private const val PREFS_NAME = "golinux_settings"
private const val KEY_MEMORY_MB = "memory_mb"
private const val DEFAULT_MEMORY_MB = 1024
private val MEMORY_OPTIONS_MB = listOf(1024, 2048, 3072, 4096, 6144, 8192)
private const val KEY_DISK_GB = "disk_gb"
private const val DEFAULT_DISK_GB = 2
private val DISK_OPTIONS_GB = listOf(2, 4, 8, 16)

private fun currentDiskGb(rootfsTotalGb: Double): Int =
    if (rootfsTotalGb <= 0.0) 0 else Math.round(rootfsTotalGb).toInt()

private fun memoryLabel(mb: Int): String =
    if (mb % 1024 == 0) "${mb / 1024} GB" else "$mb MB"

private fun readUi(context: Context): UiState {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val prefMemoryMb = prefs.getInt(KEY_MEMORY_MB, DEFAULT_MEMORY_MB)
    val active = LinuxState.phase == "running" || LinuxState.phase == "starting"
    val effectiveMemoryMb = if (active && LinuxState.memoryMb > 0) LinuxState.memoryMb else prefMemoryMb
    val distro = if (active) LinuxState.distro else prefs.guestDistro()
    val backend = if (active) LinuxState.backend else prefs.guestBackend()
    val rootfs = if (backend == Backend.GVX) {
        findGvxVolume(context, distro.gvxVolume)
    } else {
        File(File(File(context.filesDir, "golinux"), "disks"), distro.rootDisk)
    }
    var usedBytes = 0L
    var totalBytes = 0L
    if (rootfs != null && rootfs.exists()) {
        try {
            val st = Os.stat(rootfs.absolutePath)
            usedBytes = st.st_blocks * 512L
            totalBytes = st.st_size
        } catch (_: Throwable) {
            usedBytes = rootfs.length()
            totalBytes = rootfs.length()
        }
    }
    return UiState(
        phase = LinuxState.phase,
        status = LinuxState.status,
        detail = LinuxState.detail,
        sshReady = LinuxState.sshReady,
        logs = LinuxState.logLines.toList().takeLast(8),
        rootfsUsedMb = usedBytes / 1048576.0,
        rootfsTotalGb = totalBytes / 1073741824.0,
        memoryMb = effectiveMemoryMb,
        cpuCount = if (active) LinuxState.cpuCount else prefs.guestCpuCount(),
        jitMode = if (active) LinuxState.jitMode else prefs.guestJit(),
        distro = distro,
        backend = backend,
        ipAddress = localIpv4(),
    )
}

private fun findGvxVolume(context: Context, name: String): File? {
    val fileName = "$name.ext4"
    val roots = listOf(context.filesDir, context.cacheDir)
    for (root in roots) {
        root.walkTopDown().maxDepth(4).forEach { f ->
            if (f.isFile && f.name == fileName) return f
        }
    }
    return null
}

private fun startVm(context: Context) {
    val intent = Intent(context, LinuxService::class.java).setAction(LinuxService.ACTION_START)
    context.startForegroundService(intent)
}

private fun stopVm(context: Context) {
    val intent = Intent(context, LinuxService::class.java).setAction(LinuxService.ACTION_STOP)
    context.startService(intent)
}

private fun copyText(context: Context, label: String, text: String) {
    val cm = context.getSystemService(ClipboardManager::class.java)
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "已复制：$text", Toast.LENGTH_SHORT).show()
}

// ---------------------------------------------------------------------------
// App root
// ---------------------------------------------------------------------------

@Composable
private fun GoLinuxApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    var onboarded by remember { mutableStateOf(prefs.getBoolean("onboarded", false)) }
    var cpuPref by remember { mutableIntStateOf(prefs.guestCpuCount()) }
    var jitPref by remember { mutableStateOf(prefs.guestJit()) }
    var memoryPref by remember { mutableIntStateOf(prefs.getInt(KEY_MEMORY_MB, DEFAULT_MEMORY_MB)) }
    var diskPref by remember { mutableIntStateOf(prefs.getInt(KEY_DISK_GB, DEFAULT_DISK_GB)) }
    var distroPref by remember { mutableStateOf(prefs.guestDistro()) }
    var backendPref by remember { mutableStateOf(prefs.guestBackend()) }
    var tab by remember { mutableIntStateOf(0) }
    // Mount the terminal lazily on first visit, then keep it mounted so the
    // guest PTY shell is not torn down and recreated on every tab switch.
    var terminalMounted by remember { mutableStateOf(false) }
    var ui by remember { mutableStateOf(readUi(context)) }
    var refreshTick by remember { mutableIntStateOf(0) }

    val darkTheme = isSystemInDarkTheme()

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !darkTheme
            controller.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(refreshTick) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        while (true) {
            ui = readUi(context)
            delay(350)
        }
    }

    GoLinuxTheme(darkTheme = darkTheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            if (!onboarded) {
                OnboardingScreen(
                    diskPref = diskPref,
                    onDiskChange = { value ->
                        diskPref = value
                        prefs.edit().putInt(KEY_DISK_GB, value).apply()
                    },
                    onFinish = {
                        prefs.edit().putBoolean("onboarded", true).apply()
                        onboarded = true
                    }
                )
            } else {
                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = tab == 0,
                                onClick = { tab = 0 },
                                icon = { Icon(Icons.Rounded.Home, contentDescription = "首页") },
                                label = { Text("首页") },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                ),
                            )
                            NavigationBarItem(
                                selected = tab == 1,
                                onClick = { tab = 1 },
                                icon = { Icon(Icons.Rounded.Terminal, contentDescription = "终端") },
                                label = { Text("终端") },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                ),
                            )
                            NavigationBarItem(
                                selected = tab == 2,
                                onClick = { tab = 2 },
                                icon = { Icon(Icons.Rounded.Settings, contentDescription = "设置") },
                                label = { Text("设置") },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                ),
                            )
                        }
                    }
                ) { innerPadding ->
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (tab == 1 && !terminalMounted) terminalMounted = true
                        if (terminalMounted) {
                            TerminalScreen(
                                ui = ui,
                                visible = tab == 1,
                                modifier = Modifier.fillMaxSize().padding(innerPadding).consumeWindowInsets(innerPadding),
                            )
                        }
                        if (tab == 0) {
                            Surface(
                                modifier = Modifier.fillMaxSize().swallowPointer(),
                                color = MaterialTheme.colorScheme.background,
                            ) {
                                HomeScreen(
                                    ui = ui,
                                    modifier = Modifier.padding(innerPadding),
                            onStart = { startVm(context) },
                            onStop = { stopVm(context) },
                            onCopy = { label, text -> copyText(context, label, text) },
                                    onCopyLogs = { copyText(context, "GoLinux 日志", buildLogText()) },
                                )
                            }
                        } else if (tab == 2) {
                            Surface(
                                modifier = Modifier.fillMaxSize().swallowPointer(),
                                color = MaterialTheme.colorScheme.background,
                            ) {
                                SettingsScreen(
                            ui = ui,
                            backendPref = backendPref,
                            onBackendChange = { value ->
                                backendPref = value
                                prefs.edit().putString(KEY_BACKEND, value.name).apply()
                                val running = ui.phase == "running" || ui.phase == "starting"
                                if (running) {
                                    // LinuxService watches the preference on the next START intent
                                    // and restarts with the selected backend automatically.
                                    startVm(context)
                                }
                                Toast.makeText(
                                    context,
                                    if (running) "正在切换到 ${value.label}…" else "后端已设为 ${value.label}",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                            distroPref = distroPref,
                            onDistroChange = { value ->
                                distroPref = value
                                prefs.edit().putString(KEY_GUEST_DISTRO, value.id).apply()
                                val running = ui.phase == "running" || ui.phase == "starting"
                                Toast.makeText(
                                    context,
                                    if (running) "已选择 ${value.title}，重启虚拟机后生效"
                                    else "系统镜像已设为 ${value.title}（${value.tag}）",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                            cpuPref = cpuPref,
                            onCpuChange = { value ->
                                cpuPref = value
                                prefs.edit().putInt(KEY_CPU_COUNT, value).apply()
                            },
                            jitPref = jitPref,
                            memoryPref = memoryPref,
                            onMemoryChange = { value ->
                                memoryPref = value
                                prefs.edit().putInt(KEY_MEMORY_MB, value).apply()
                                val running = ui.phase == "running" || ui.phase == "starting"
                                Toast.makeText(
                                    context,
                                    if (running) "已保存为 ${memoryLabel(value)}，重启虚拟机后生效"
                                    else "内存已设为 ${memoryLabel(value)}",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                            diskPref = diskPref,
                            onDiskChange = { value ->
                                diskPref = value
                                prefs.edit().putInt(KEY_DISK_GB, value).apply()
                                val running = ui.phase == "running" || ui.phase == "starting"
                                Toast.makeText(
                                    context,
                                    if (running) "已保存为 ${value} GB，重启虚拟机后生效"
                                    else "磁盘已设为 ${value} GB，下次启动生效",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                            onCopyLogs = { copyText(context, "GoLinux 日志", buildLogText()) },
                            onClearRootfs = {
                                if (ui.phase == "running" || ui.phase == "starting") {
                                    Toast.makeText(context, "请先停止虚拟机", Toast.LENGTH_SHORT).show()
                                } else {
                                    val distro = prefs.guestDistro()
                                    val backend = prefs.guestBackend()
                                    val rootfs = if (backend == Backend.GVX) {
                                        findGvxVolume(context, distro.gvxVolume)
                                    } else {
                                        File(File(File(context.filesDir, "golinux"), "disks"), distro.rootDisk)
                                    }
                                    val marker = rootfs?.parentFile?.let { File(it, rootfs.name + ".needresize") }
                                    val deleted = if (rootfs != null && rootfs.exists()) rootfs.delete() else true
                                    marker?.delete()
                                    val name = rootfs?.name ?: distro.gvxVolume + ".ext4"
                                    LinuxState.log(
                                        timestamp() + if (deleted) "已清除${backend.label}根盘 $name（${distro.title}）" else "清除根盘失败"
                                    )
                                    Toast.makeText(
                                        context,
                                        if (deleted) "根盘已删除，下次启动会重新创建" else "删除失败",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    refreshTick++
                                }
                            },
                                    modifier = Modifier.padding(innerPadding),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun buildLogText(): String =
    if (LinuxState.logLines.isEmpty()) "（暂无日志）" else LinuxState.logLines.joinToString("\n")

private fun timestamp(): String =
    "[" + SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + "] "

// ---------------------------------------------------------------------------
// Onboarding
// ---------------------------------------------------------------------------

@Composable
private fun OnboardingScreen(
    diskPref: Int,
    onDiskChange: (Int) -> Unit,
    onFinish: () -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp),
        ) {
            Spacer(Modifier.height(12.dp))
            Image(
                painter = painterResource(R.drawable.logo),
                contentDescription = "GoLinux logo",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(22.dp)),
            )
            Spacer(Modifier.height(18.dp))
            Text(
                "GoLinux",
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "在 Android 上运行的 Linux 虚拟机（Alpine / Debian）\n真实内核 · ext4 持久根盘 · 自动 SSH",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(26.dp))
            StepCard(
                number = 1,
                title = "持久化存储",
                description = "首次启动会在 App 私有目录创建稀疏 ext4 镜像 rootfs.img（Debian 用 rootfs-debian.img），装包和系统改动直接写入手机闪存，实际按需占用；可在设置里调整大小，下次启动时离线扩容或缩容。",
            ) {
                Spacer(Modifier.height(8.dp))
                DISK_OPTIONS_GB.forEachIndexed { index, gb ->
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                    DiskRow("$gb GB", gb, diskPref, 0, onDiskChange)
                }
            }
            Spacer(Modifier.height(12.dp))
            StepCard(
                number = 2,
                title = "虚拟机配置",
                description = "Alpine 3.22.8（musl）或 Debian 13（glibc）· 默认 1 GB 内存（设置里可调 1–8 GB，重启生效）· 2、4 或 6 vCPU · 设置里可选择 JIT 和系统镜像。启动后在后台保持运行，切到其他 App 不会断。",
            )
            Spacer(Modifier.height(12.dp))
            StepCard(
                number = 3,
                title = "自动 SSH 远程",
                description = "每次启动虚拟机都会自动拉起 sshd，并发布到手机 0.0.0.0:2224。默认账号 root，密码 golinux。",
            )
            Spacer(Modifier.height(26.dp))
            Button(
                onClick = onFinish,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Text("开始使用", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "首次启动会创建本地根盘。首次启用 SSH 需要联网安装 OpenSSH。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
    }
}

@Composable
private fun StepCard(
    number: Int,
    title: String,
    description: String,
    extra: @Composable () -> Unit = {},
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    number.toString(),
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                )
            }
            Spacer(Modifier.width(14.dp))
            Column {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 20.sp,
                )
                extra()
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Home
// ---------------------------------------------------------------------------

@Composable
private fun HomeScreen(
    ui: UiState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onCopy: (String, String) -> Unit,
    onCopyLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { HomeHeader(ui.phase) }
        item { HeroCard(ui, onStart, onStop) }
        item { StatsRow(ui) }
        item { SshCard(ui, onCopy) }
        item { LogCard(ui.logs, onCopyLogs) }
        item {
            Text(
                if (ui.backend == Backend.GVX)
                    "gvx 独立 ext4lite 卷自动增长，重启后 /usr、/etc、/var 保留；切换后端需重新安装软件。"
                else
                    "ext4 根盘直接写入手机闪存，重启后 /usr、/etc、/var 保留；/tmp 不保留。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun HomeHeader(phase: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                "GoLinux",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                "Linux VM · Alpine / Debian",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        StatusPill(phase)
    }
}

@Composable
private fun StatusPill(phase: String) {
    val (label, color) = when (phase) {
        "running" -> "运行中" to Color(0xFF2EAD5B)
        "starting" -> "启动中" to Color(0xFFE59A1A)
        "failed" -> "启动失败" to MaterialTheme.colorScheme.error
        else -> "已停止" to MaterialTheme.colorScheme.outline
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color),
        )
        Spacer(Modifier.width(6.dp))
        Text(label, color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun HeroCard(ui: UiState, onStart: () -> Unit, onStop: () -> Unit) {
    val running = ui.phase == "running"
    val starting = ui.phase == "starting"
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(
                            if (running) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Computer,
                        contentDescription = null,
                        tint = if (running) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(30.dp),
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        ui.status,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        ui.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (starting) {
                Spacer(Modifier.height(16.dp))
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "首次启动正在创建 ext4 根盘。首次启用 SSH 需要联网安装 OpenSSH。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(18.dp))
            when {
                running -> Button(
                    onClick = onStop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Icon(Icons.Rounded.Stop, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("停止虚拟机", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
                starting -> Button(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("正在启动…", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
                else -> Button(
                    onClick = onStart,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF2EAD5B),
                        contentColor = Color.White,
                    ),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("启动虚拟机", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    "启动后自动开启 SSH · 端口 2224",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StatsRow(ui: UiState) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val used = if (ui.rootfsTotalGb > 0) {
            if (ui.rootfsUsedMb >= 1024) String.format(Locale.US, "%.2f GB", ui.rootfsUsedMb / 1024.0)
            else String.format(Locale.US, "%.0f MB", ui.rootfsUsedMb)
        } else {
            "未创建"
        }
        StatCard(
            modifier = Modifier.weight(1f),
            icon = Icons.Rounded.Storage,
            value = used,
            label = "根盘占用",
            sub = if (ui.backend == Backend.GVX) "ext4lite 卷 · 自动增长"
                  else if (ui.rootfsTotalGb > 0) String.format(Locale.US, "共 %.0f GB · ext4", ui.rootfsTotalGb)
                  else "首次启动创建",
        )
        StatCard(
            modifier = Modifier.weight(1f),
            icon = Icons.Rounded.Memory,
            value = memoryLabel(ui.memoryMb),
            label = "内存",
            sub = "内存配置",
        )
        StatCard(
            modifier = Modifier.weight(1f),
            icon = Icons.Rounded.Speed,
            value = "${ui.cpuCount} vCPU",
            label = "处理器",
            sub = ui.jitMode.label,
        )
    }
}

@Composable
private fun StatCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    value: String,
    label: String,
    sub: String,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(17.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            Text(
                sub,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SshCard(ui: UiState, onCopy: (String, String) -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Usb,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "SSH 远程",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        if (ui.sshReady) "sshd 已就绪 · 手机端口 2224" else "虚拟机启动后自动开启",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (ui.sshReady) Color(0xFF2EAD5B) else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (ui.sshReady) {
                    Icon(
                        Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = Color(0xFF2EAD5B),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            val ip = ui.ipAddress
            Spacer(Modifier.height(12.dp))
            if (ip != null) {
                CopyRow("本机 IP", ip, onCopy)
            } else {
                Text(
                    "本机 IP：未检测到 WiFi/局域网 IPv4（连接 WiFi 后显示）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (ui.sshReady) {
                Spacer(Modifier.height(10.dp))
                CopyRow("USB 端口转发", "adb forward tcp:2224 tcp:2224", onCopy)
                Spacer(Modifier.height(10.dp))
                CopyRow("SSH 登录", "ssh -p 2224 root@127.0.0.1", onCopy)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CredentialChip("用户 root", "root", onCopy, Modifier.weight(1f))
                    CredentialChip("密码 golinux", "golinux", onCopy, Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                if (ip != null) {
                    CopyRow("WiFi SSH 登录", "ssh -p 2224 root@$ip", onCopy)
                } else {
                    Text(
                        "手机连接 WiFi 后也可直接：ssh -p 2224 root@<手机 IP>",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Spacer(Modifier.height(12.dp))
                Text(
                    "启动虚拟机后会自动安装并拉起 sshd，发布 0.0.0.0:2224 → guest 22，无需手动操作。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 20.sp,
                )
            }
        }
    }
}

@Composable
private fun CopyRow(label: String, value: String, onCopy: (String, String) -> Unit) {
    Column {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    value,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = { onCopy(label, value) }) {
                Icon(
                    Icons.Rounded.ContentCopy,
                    contentDescription = "复制",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun CredentialChip(
    label: String,
    value: String,
    onCopy: (String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable { onCopy(label, value) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Icon(
            Icons.Rounded.ContentCopy,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(15.dp),
        )
    }
}

@Composable
private fun LogCard(logs: List<String>, onCopyLogs: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "运行日志",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onCopyLogs) {
                    Text("复制", fontSize = 12.sp)
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(12.dp),
            ) {
                Text(
                    if (logs.isEmpty()) "暂无日志" else logs.joinToString("\n"),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Settings
// ---------------------------------------------------------------------------

@Composable
private fun SettingsScreen(
    ui: UiState,
    backendPref: Backend,
    onBackendChange: (Backend) -> Unit,
    distroPref: GuestDistro,
    onDistroChange: (GuestDistro) -> Unit,
    memoryPref: Int,
    onMemoryChange: (Int) -> Unit,
    cpuPref: Int,
    onCpuChange: (Int) -> Unit,
    jitPref: GuestJit,
    diskPref: Int,
    onDiskChange: (Int) -> Unit,
    onCopyLogs: () -> Unit,
    onClearRootfs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showClearDialog by remember { mutableStateOf(false) }
    val running = ui.phase == "running" || ui.phase == "starting"
    val curDiskGb = currentDiskGb(ui.rootfsTotalGb)
    val diskTotalText = if (ui.rootfsTotalGb > 0) String.format(Locale.US, "%.1f GB", ui.rootfsTotalGb) else "未创建"
    val used = if (ui.rootfsTotalGb > 0) {
        if (ui.rootfsUsedMb >= 1024) String.format(Locale.US, "%.2f GB", ui.rootfsUsedMb / 1024.0)
        else String.format(Locale.US, "%.0f MB", ui.rootfsUsedMb)
    } else {
        "未创建"
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("清除根盘数据？") },
            text = { Text("将删除当前后端 ${ui.backend.label} 下 ${ui.distro.title} 的根盘及其中安装的所有软件和配置。下次启动会重新创建一个空盘；另一个后端和发行版的根盘不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    showClearDialog = false
                    onClearRootfs()
                }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("取消")
                }
            },
        )
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column {
                Text(
                    "设置",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    "虚拟机配置与存储管理",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item {
            SettingsCard(title = "运行后端") {
                Backend.entries.forEach { backend ->
                    val selected = backendPref == backend
                    Row(
                        modifier = Modifier.fillMaxWidth().selectable(
                            selected = selected,
                            role = Role.RadioButton,
                            onClick = { onBackendChange(backend) },
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                backend.label,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                backend.summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        RadioButton(selected = selected, onClick = null)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "两个后端共用同一份 ext4 根盘（GVXIP-002 格式），切换时自动重启并翻转 inline_data 特性位，已安装软件与用户文件互通；旧版根盘会自动备份为 *.legacy-*。两边都复用同一个 SSH 端口 2224 与 root/golinux 密码。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 18.sp,
                )
            }
        }

        item {
            SettingsCard(title = "系统镜像") {
                GuestDistro.entries.forEach { distro ->
                    val selected = distroPref == distro
                    Row(
                        modifier = Modifier.fillMaxWidth().selectable(
                            selected = selected,
                            role = Role.RadioButton,
                            onClick = { onDistroChange(distro) },
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "${distro.title} · ${distro.tag}",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                distro.summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        RadioButton(selected = selected, onClick = null)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    if (running && ui.distro != distroPref) {
                        "当前为 ${ui.distro.title}，重启虚拟机后使用 ${distroPref.title}；两个发行版各自使用独立根盘（${ui.distro.rootDisk} / ${distroPref.rootDisk}）。"
                    } else {
                        "Alpine 使用 rootfs.img，Debian 使用 rootfs-debian.img，切换互不影响；需重启虚拟机生效。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 18.sp,
                )
            }
        }

        item {
            SettingsCard(title = "处理器") {
                CPU_OPTIONS.forEach { count ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onCpuChange(count) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("$count vCPU", modifier = Modifier.weight(1f))
                        RadioButton(selected = cpuPref == count, onClick = { onCpuChange(count) })
                    }
                }
                Text(
                    if (running && ui.cpuCount != cpuPref) "当前为 ${ui.cpuCount} vCPU，重启后使用 $cpuPref vCPU。"
                    else "核数设置在启动时生效。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (backendPref == Backend.GOLINUX) {
            item {
                SettingsCard(title = "JIT") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(GuestJit.BASIC_BLOCK.label, modifier = Modifier.weight(1f))
                    }
                    Text(
                        "多 vCPU 使用 BasicBlockJIT（基础块 JIT），启动时生效。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item {
            SettingsCard(title = "内存") {
                MEMORY_OPTIONS_MB.forEachIndexed { index, mb ->
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                    MemoryRow(memoryLabel(mb), mb, memoryPref, onMemoryChange)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    if (running && ui.memoryMb != memoryPref) {
                        "当前运行中为 ${memoryLabel(ui.memoryMb)}，已选择 ${memoryLabel(memoryPref)}，重启虚拟机后生效。"
                    } else if (running) {
                        "当前运行中为 ${memoryLabel(ui.memoryMb)}，修改内存需重启虚拟机。"
                    } else {
                        "内存仅在启动时生效；宿主机按 guest 实际使用量占用，选 4 GB 以上建议手机剩余内存充足（8 GB 机型谨慎选择 6–8 GB）。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 18.sp,
                )
            }
        }

        item {
            SettingsCard(title = "磁盘") {
                if (backendPref == Backend.GVX) {
                    Text(
                        "gvx 使用独立的 ext4lite 持久卷（${ui.distro.gvxVolume}），按 16 MiB 步进自动增长，随实际安装量占用空间，无需手动设定上限或扩缩盘。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 18.sp,
                    )
                } else {
                DISK_OPTIONS_GB.forEachIndexed { index, gb ->
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                    DiskRow("$gb GB", gb, diskPref, 0, onDiskChange)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    when {
                        curDiskGb == 0 -> "首次启动会按所选大小创建 ext4 根盘（稀疏文件，按实际写入占用）。"
                        running && diskPref > curDiskGb -> "当前根盘 ${curDiskGb} GB，已选择 ${diskPref} GB，重启虚拟机后扩容。"
                        running && diskPref < curDiskGb -> "当前根盘 ${curDiskGb} GB，已选择 ${diskPref} GB，重启虚拟机后缩容（数据需放得下）。"
                        running -> "当前根盘 ${curDiskGb} GB；调整大小需要重启虚拟机。"
                        diskPref > curDiskGb -> "下次启动时将把根盘从 ${curDiskGb} GB 扩容到 ${diskPref} GB。"
                        diskPref < curDiskGb -> "下次启动时将把根盘从 ${curDiskGb} GB 缩容到 ${diskPref} GB（数据需放得下，否则保持原大小）。"
                        else -> "根盘已创建为 ${curDiskGb} GB；可在上方调整大小，下次启动生效。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 18.sp,
                )
                }
            }
        }

        item {
            SettingsCard(title = "虚拟机") {
                InfoRow("后端", ui.backend.label)
                InfoRow("Linux 发行版", "${ui.distro.title}（${ui.distro.tag}）")
                InfoRow("内核", if (ui.backend == Backend.GVX) "gVisor Sentry (systrap)" else "Linux 7.3.8 aarch64")
                InfoRow("内存", if (running) memoryLabel(ui.memoryMb) else memoryLabel(memoryPref))
                InfoRow("处理器", "${if (running) ui.cpuCount else cpuPref} vCPU · ${if (ui.backend == Backend.GVX) "原生执行" else (if (running) ui.jitMode.label else jitPref.label)}")
                InfoRow(
                    "根盘",
                    if (ui.backend == Backend.GVX) {
                        if (ui.rootfsTotalGb > 0) "ext4lite 卷（${ui.distro.gvxVolume}，${String.format(Locale.US, "%.1f", ui.rootfsUsedMb / 1024.0)} GB）"
                        else "ext4lite 卷（${ui.distro.gvxVolume}，首次启动创建）"
                    } else if (ui.rootfsTotalGb > 0) {
                        "${String.format(Locale.US, "%.0f", ui.rootfsTotalGb)} GB ext4（${ui.distro.rootDisk}）"
                    } else {
                        "${diskPref} GB ext4（首次启动创建）"
                    }
                )
                InfoRow("SSH", "启动后自动开启 · 端口 2224")
                InfoRow("启动方式", "手动启动 · 前台服务保活")
            }
        }

        item {
            SettingsCard(title = "存储") {
                InfoRow("根盘实际占用", "$used / $diskTotalText")
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = {
                        if (ui.phase == "running" || ui.phase == "starting") {
                            showClearDialog = false
                        }
                        showClearDialog = true
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("清除根盘数据")
                }
                if (ui.phase == "running" || ui.phase == "starting") {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "虚拟机运行中无法清除，请先在首页停止虚拟机。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item {
            SettingsCard(title = "日志") {
                Text(
                    "运行日志会显示在首页，也可以复制全部日志用于排查。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onCopyLogs,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("复制全部日志")
                }
            }
        }

        item {
            SettingsCard(title = "关于") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(
                            "GoLinux ${ui.backend.label}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            "go-linux / gvx · Alpine / Debian · 独立持久根盘",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun DiskRow(label: String, valueGb: Int, currentGb: Int, minGb: Int, onChange: (Int) -> Unit) {
    val enabled = valueGb >= minGb
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onChange(valueGb) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
            )
            Text(
                when {
                    !enabled -> "当前根盘更大，不能缩小"
                    valueGb == 2 -> "默认 · 轻量使用"
                    valueGb == 4 -> "日常推荐 · 可装较多软件"
                    valueGb == 8 -> "容器 / 大项目"
                    else -> "上限 · 稀疏文件按需占用"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
            )
        }
        RadioButton(
            selected = currentGb == valueGb,
            enabled = enabled,
            onClick = { onChange(valueGb) },
        )
    }
}

@Composable
private fun MemoryRow(label: String, valueMb: Int, currentMb: Int, onChange: (Int) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onChange(valueMb) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                when (valueMb) {
                    1024 -> "默认 · 日常使用与编译标准库"
                    2048 -> "更大 page cache，适合较大项目"
                    3072 -> "编译更吃内存的任务"
                    4096 -> "4 GB · 大项目编译、IDE 更从容"
                    6144 -> "6 GB · 重度编译与多任务"
                    else -> "8 GB · 建议手机可用内存充足时选择"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        RadioButton(
            selected = currentMb == valueMb,
            onClick = { onChange(valueMb) },
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Medium,
        )
    }
}

// Opaque tab content shown above the still-mounted terminal; consume pointer
// input so taps on empty areas never reach the terminal underneath.
private fun Modifier.swallowPointer(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            awaitPointerEvent()
        }
    }
}
