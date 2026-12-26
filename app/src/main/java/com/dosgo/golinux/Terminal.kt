package com.dosgo.golinux

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.dosgo.golinux.mobile.Mobile
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import java.io.File
import java.util.concurrent.Executors

/** TerminalSession subclass that forwards each PTY resize to the Go side. */
private class GolinuxTerminalSession(
    shellPath: String,
    cwd: String,
    args: Array<String>,
    env: Array<String>?,
    transcriptRows: Int,
    client: TerminalSessionClient,
    private val resizeGuest: Boolean = true,
) : TerminalSession(shellPath, cwd, args, env, transcriptRows, client) {
    private var lastColumns = -1
    private var lastRows = -1

    override fun updateSize(columns: Int, rows: Int, cellWidthPixels: Int, cellHeightPixels: Int) {
        super.updateSize(columns, rows, cellWidthPixels, cellHeightPixels)
        if (columns != lastColumns || rows != lastRows) {
            lastColumns = columns
            lastRows = rows
            resizeExecutor.execute {
                runCatching { if (resizeGuest) Mobile.resizeTerminal(rows.toLong(), columns.toLong()) }
            }
        }
    }

    private companion object {
        val resizeExecutor = Executors.newSingleThreadExecutor()
    }
}

@Composable
internal fun TerminalScreen(ui: UiState, visible: Boolean = true, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val running = ui.phase == "running"
    if (!running) {
        Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "终端不可用",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "请先在首页启动虚拟机",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }
    val gvxMode = ui.backend == Backend.GVX
    val main = remember { Handler(Looper.getMainLooper()) }
    val io = remember { Executors.newSingleThreadExecutor() }
    var status by remember { mutableStateOf("正在连接…") }
    var disconnected by remember { mutableStateOf(false) }
    var reconnectKey by remember { mutableIntStateOf(0) }
    var fontSize by remember { mutableIntStateOf(14) }
    var extraCtrl by remember { mutableStateOf(false) }
    var extraAlt by remember { mutableStateOf(false) }
    val viewRef = remember { mutableStateOf<TerminalView?>(null) }
    var session by remember { mutableStateOf<TerminalSession?>(null) }

    val sessionClient = remember {
        object : TerminalSessionClient {
            override fun onTextChanged(changedSession: TerminalSession) {
                main.post { viewRef.value?.onScreenUpdated() }
            }

            override fun onTitleChanged(changedSession: TerminalSession) {}
            override fun onSessionFinished(finishedSession: TerminalSession) {
                main.post {
                    if (session === finishedSession) {
                        disconnected = true
                        status = "会话已结束"
                    }
                }
            }

            override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
                cm.setPrimaryClip(ClipData.newPlainText("terminal", text))
            }

            override fun onPasteTextFromClipboard(session: TerminalSession?) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
                val text = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() ?: return
                val emu = session?.emulator
                if (emu != null) {
                    emu.paste(text)
                } else {
                    val bytes = text.toByteArray(Charsets.UTF_8)
                    session?.write(bytes, 0, bytes.size)
                }
            }

            override fun onBell(session: TerminalSession) {}
            override fun onColorsChanged(session: TerminalSession) {}
            override fun onTerminalCursorStateChange(state: Boolean) {}
            override fun setTerminalShellPid(session: TerminalSession, pid: Int) {}
            override fun getTerminalCursorStyle(): Int = 0
            override fun getTerminalVersionString(): String = "GoLinux"
            override fun logError(tag: String?, message: String?) {
                Log.e(tag ?: "Terminal", message ?: "")
            }

            override fun logWarn(tag: String?, message: String?) {
                Log.w(tag ?: "Terminal", message ?: "")
            }

            override fun logInfo(tag: String?, message: String?) {
                Log.i(tag ?: "Terminal", message ?: "")
            }

            override fun logDebug(tag: String?, message: String?) {
                Log.d(tag ?: "Terminal", message ?: "")
            }

            override fun logVerbose(tag: String?, message: String?) {
                Log.v(tag ?: "Terminal", message ?: "")
            }

            override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {
                Log.e(tag ?: "Terminal", message ?: "", e)
            }

            override fun logStackTrace(tag: String?, e: Exception?) {
                Log.e(tag ?: "Terminal", "", e)
            }
        }
    }

    val viewClient = remember {
        object : TerminalViewClient {
            override fun onScale(scale: Float): Float {
                if (scale < 0.9f || scale > 1.1f) {
                    val next = (fontSize + if (scale < 1f) -1 else 1).coerceIn(8, 32)
                    if (next != fontSize) fontSize = next
                    return 1.0f
                }
                return scale
            }

            override fun onSingleTapUp(e: MotionEvent?) {
                val v = viewRef.value ?: return
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
                imm.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)
            }

            override fun shouldBackButtonBeMappedToEscape(): Boolean = false
            override fun shouldEnforceCharBasedInput(): Boolean = true
            override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
            override fun isTerminalViewSelected(): Boolean = true
            override fun copyModeChanged(copyMode: Boolean) {}

            override fun onKeyDown(keyCode: Int, e: KeyEvent?, session: TerminalSession?): Boolean {
                if (e == null) return false
                val shift = e.isShiftPressed
                val ctrl = e.isCtrlPressed || extraCtrl
                val alt = e.isAltPressed || extraAlt
                val mod = xtermModifier(shift, alt, ctrl)
                val bytes = when (keyCode) {
                    KeyEvent.KEYCODE_ENTER -> byteArrayOf(13)
                    KeyEvent.KEYCODE_DEL -> byteArrayOf(127)
                    KeyEvent.KEYCODE_TAB -> if (shift) "\u001b[Z".toByteArray() else byteArrayOf(9)
                    KeyEvent.KEYCODE_ESCAPE -> byteArrayOf(27)
                    else -> termKeyForKeyCode(keyCode)?.let {
                        encodeTermKey(it, mod, session?.emulator?.isCursorKeysApplicationMode == true)
                    }
                }
                if (bytes != null) {
                    session?.write(bytes, 0, bytes.size)
                    if (mod != 1) {
                        extraCtrl = false
                        extraAlt = false
                    }
                    return true
                }
                return false
            }

            override fun onKeyUp(keyCode: Int, e: KeyEvent?): Boolean = false
            override fun onLongPress(event: MotionEvent?): Boolean = false
            override fun readControlKey(): Boolean = extraCtrl
            override fun readAltKey(): Boolean = extraAlt
            override fun readShiftKey(): Boolean = false
            override fun readFnKey(): Boolean = false

            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession?): Boolean {
                val ctrl = ctrlDown || extraCtrl
                if (ctrl && codePoint !in 64..127) {
                    extraAlt = false
                    return false
                }
                val bytes: ByteArray = if (ctrl) {
                    byteArrayOf((codePoint and 0x1f).toByte())
                } else {
                    val charBytes = String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8)
                    if (extraAlt) byteArrayOf(27) + charBytes else charBytes
                }
                session?.write(bytes, 0, bytes.size)
                extraCtrl = false
                extraAlt = false
                return true
            }

            override fun onEmulatorSet() {}
            override fun logError(tag: String?, message: String?) {
                Log.e(tag ?: "TermView", message ?: "")
            }

            override fun logWarn(tag: String?, message: String?) {
                Log.w(tag ?: "TermView", message ?: "")
            }

            override fun logInfo(tag: String?, message: String?) {
                Log.i(tag ?: "TermView", message ?: "")
            }

            override fun logDebug(tag: String?, message: String?) {
                Log.d(tag ?: "TermView", message ?: "")
            }

            override fun logVerbose(tag: String?, message: String?) {
                Log.v(tag ?: "TermView", message ?: "")
            }

            override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {
                Log.e(tag ?: "TermView", message ?: "", e)
            }

            override fun logStackTrace(tag: String?, e: Exception?) {
                Log.e(tag ?: "TermView", "", e)
            }
        }
    }

    val view = remember {
        TerminalView(context, null).apply {
            keepScreenOn = true
            isFocusable = true
            isFocusableInTouchMode = true
            setBackgroundColor(android.graphics.Color.BLACK)
            setTerminalViewClient(viewClient)
        }
    }
    viewRef.value = view

    // Keep the PTY session alive while another tab is shown: only screen-on,
    // focus and the IME follow visibility, the shell is never reconnected.
    LaunchedEffect(visible) {
        view.keepScreenOn = visible
        if (visible) {
            if (session != null) {
                view.requestFocus()
                view.post {
                    view.updateSize()
                    view.onScreenUpdated()
                }
            }
        } else {
            view.clearFocus()
            (context as? Activity)?.let { activity ->
                WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                    .hide(WindowInsetsCompat.Type.ime())
            }
        }
    }


    LaunchedEffect(fontSize) {
        view.setTextSize(fontSize)
        view.post { view.updateSize() }
    }

    DisposableEffect(view, reconnectKey) {
        status = "正在连接…"
        disconnected = false
        val sockDir = File(context.filesDir, "golinux").apply { mkdirs() }
        val sockPath = File(sockDir, "terminal.sock").absolutePath
        io.execute {
            var error: Throwable? = null
            if (!gvxMode) {
                try {
                    Mobile.startTerminalSocket(sockPath)
                } catch (t: Throwable) {
                    error = t
                }
            }
            main.post {
                if (error != null) {
                    status = "连接失败: ${error.message}"
                    disconnected = true
                } else {
                    val sess = runCatching {
                        if (gvxMode) {
                            // gvx: run `librungvx exec -it` inside the Termux PTY; the
                            // control socket belongs to the running gvx container.
                            val gvxBin = File(context.applicationInfo.nativeLibraryDir, "librungvx.so")
                            val ctrlSock = File(sockDir, "gvx-ctrl.sock")
                            val shell = if (ui.distro == GuestDistro.ALPINE) "/bin/sh" else "/bin/bash"
                            val env = arrayOf(
                                "HOME=${context.filesDir.absolutePath}",
                                "TMPDIR=${context.cacheDir.absolutePath}",
                                "XDG_CACHE_HOME=${context.cacheDir.absolutePath}",
                                "XDG_DATA_HOME=${context.filesDir.absolutePath}",
                                "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
                                "TERM=xterm-256color",
                                "LANG=C.UTF-8",
                            )
                            GolinuxTerminalSession(
                                gvxBin.absolutePath,
                                context.filesDir.absolutePath,
                                arrayOf(
                                    gvxBin.absolutePath,
                                    "exec", "-S", ctrlSock.absolutePath,
                                    "-i", "-t", "-w", "/root",
                                    shell, "-l",
                                ),
                                env,
                                2000,
                                sessionClient,
                                resizeGuest = false,
                            )
                        } else {
                            val bridge = File(context.applicationInfo.nativeLibraryDir, "libgolinux-bridge.so")
                            GolinuxTerminalSession(
                                bridge.absolutePath,
                                sockDir.absolutePath,
                                arrayOf(bridge.absolutePath, sockPath),
                                null,
                                2000,
                                sessionClient,
                            )
                        }
                    }.onFailure {
                        status = "启动终端失败: ${it.message}"
                        disconnected = true
                    }.getOrNull()
                    if (sess != null) {
                        sess.updateSize(80, 24, 0, 0)
                        session = sess
                        view.mTermSession = sess
                        view.mEmulator = sess.emulator
                        status = "已连接"
                        view.requestFocus()
                        view.post {
                            view.updateSize()
                            view.onScreenUpdated()
                        }
                    }
                }
            }
        }
        view.setTerminalCursorBlinkerRate(500)
        view.setTerminalCursorBlinkerState(true, false)
        onDispose {
            session?.finishIfRunning()
            session = null
            (context as? Activity)?.let { activity ->
                WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                    .hide(WindowInsetsCompat.Type.ime())
            }
        }
    }

    val onExtraKey: (String) -> Unit = { label ->
        val sess = session
        when (label) {
            "CTRL" -> extraCtrl = !extraCtrl
            "ALT" -> extraAlt = !extraAlt
            "PASTE" -> sessionClient.onPasteTextFromClipboard(sess)
            else -> {
                val appCursor = sess?.emulator?.isCursorKeysApplicationMode == true
                val mod = xtermModifier(false, extraAlt, extraCtrl)
                val bytes = when (label) {
                    "ESC" -> byteArrayOf(27)
                    "TAB" -> byteArrayOf(9)
                    "←" -> encodeTermKey(TermKey.LEFT, mod, appCursor)
                    "↑" -> encodeTermKey(TermKey.UP, mod, appCursor)
                    "↓" -> encodeTermKey(TermKey.DOWN, mod, appCursor)
                    "→" -> encodeTermKey(TermKey.RIGHT, mod, appCursor)
                    "-" -> if (extraAlt) byteArrayOf(27) + "-".toByteArray() else "-".toByteArray()
                    "/" -> if (extraAlt) byteArrayOf(27) + "/".toByteArray() else "/".toByteArray()
                    "|" -> if (extraAlt) byteArrayOf(27) + "|".toByteArray() else "|".toByteArray()
                    else -> termKeyForLabel(label)?.let { encodeTermKey(it, mod, appCursor) }
                }
                if (bytes != null) {
                    sess?.write(bytes, 0, bytes.size)
                    extraCtrl = false
                    extraAlt = false
                }
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ComposeColor(0xFF0B0F0B))
            .imePadding(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "终端 · ${ui.distro.title}",
                style = MaterialTheme.typography.bodySmall,
                color = ComposeColor(0xFF8AD6A1),
            )
            Spacer(Modifier.weight(1f))
            Text(
                status,
                style = MaterialTheme.typography.bodySmall,
                color = ComposeColor(0xFF9AA39A),
            )
            if (disconnected) {
                TextButton(onClick = { reconnectKey++ }) {
                    Text("重连", color = ComposeColor(0xFF8AD6A1))
                }
            } else {
                Spacer(Modifier.width(8.dp))
            }
        }
        AndroidView(
            factory = { view },
            update = {},
            modifier = Modifier.fillMaxWidth().weight(1f),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .background(ComposeColor(0xFF151B15))
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf("ESC", "TAB", "CTRL", "←", "↑", "↓", "→", "ALT", "PASTE", "-", "/", "|").forEach { label ->
                val active = (label == "CTRL" && extraCtrl) || (label == "ALT" && extraAlt)
                Text(
                    text = label,
                    color = if (active) ComposeColor(0xFF052F16) else ComposeColor(0xFFDFE4DD),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) ComposeColor(0xFF8AD6A1) else ComposeColor(0xFF242B24))
                        .clickable { onExtraKey(label) }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                )
            }
        }
    }
}
