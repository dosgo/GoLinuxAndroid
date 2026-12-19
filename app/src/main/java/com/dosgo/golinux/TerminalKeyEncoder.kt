package com.dosgo.golinux

import android.view.KeyEvent

/**
 * Pure xterm key-sequence encoding shared by the terminal's onKeyDown and the
 * extra-keys row (adapted from Podroid).
 */

/** xterm CSI modifier: 1=none, 2=shift, 3=alt, 4=shift+alt, 5=ctrl,
 *  6=ctrl+shift, 7=ctrl+alt, 8=all. */
internal fun xtermModifier(shift: Boolean, alt: Boolean, ctrl: Boolean): Int =
    1 + (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)

internal enum class TermKey {
    UP, DOWN, RIGHT, LEFT, HOME, END,
    PAGE_UP, PAGE_DOWN, INSERT, DELETE,
    F1, F2, F3, F4, F5, F6, F7, F8, F9, F10, F11, F12,
}

private val CURSOR_FINAL = mapOf(
    TermKey.UP to 'A', TermKey.DOWN to 'B', TermKey.RIGHT to 'C', TermKey.LEFT to 'D',
    TermKey.HOME to 'H', TermKey.END to 'F',
)

private val SS3_FINAL = mapOf(
    TermKey.F1 to 'P', TermKey.F2 to 'Q', TermKey.F3 to 'R', TermKey.F4 to 'S',
)

private val TILDE_N = mapOf(
    TermKey.INSERT to 2, TermKey.DELETE to 3, TermKey.PAGE_UP to 5, TermKey.PAGE_DOWN to 6,
    TermKey.F5 to 15, TermKey.F6 to 17, TermKey.F7 to 18, TermKey.F8 to 19, TermKey.F9 to 20,
    TermKey.F10 to 21, TermKey.F11 to 23, TermKey.F12 to 24,
)

internal fun encodeTermKey(key: TermKey, mod: Int, appCursor: Boolean): ByteArray {
    CURSOR_FINAL[key]?.let { final ->
        return if (mod == 1) {
            if (appCursor) "\u001BO$final".toByteArray() else "\u001B[$final".toByteArray()
        } else {
            "\u001B[1;$mod$final".toByteArray()
        }
    }
    SS3_FINAL[key]?.let { final ->
        return if (mod == 1) "\u001BO$final".toByteArray() else "\u001B[1;$mod$final".toByteArray()
    }
    val n = TILDE_N.getValue(key)
    return if (mod == 1) "\u001B[$n~".toByteArray() else "\u001B[$n;$mod~".toByteArray()
}

internal fun termKeyForKeyCode(keyCode: Int): TermKey? = when (keyCode) {
    KeyEvent.KEYCODE_DPAD_UP -> TermKey.UP
    KeyEvent.KEYCODE_DPAD_DOWN -> TermKey.DOWN
    KeyEvent.KEYCODE_DPAD_RIGHT -> TermKey.RIGHT
    KeyEvent.KEYCODE_DPAD_LEFT -> TermKey.LEFT
    KeyEvent.KEYCODE_MOVE_HOME -> TermKey.HOME
    KeyEvent.KEYCODE_MOVE_END -> TermKey.END
    KeyEvent.KEYCODE_PAGE_UP -> TermKey.PAGE_UP
    KeyEvent.KEYCODE_PAGE_DOWN -> TermKey.PAGE_DOWN
    KeyEvent.KEYCODE_INSERT -> TermKey.INSERT
    KeyEvent.KEYCODE_FORWARD_DEL -> TermKey.DELETE
    KeyEvent.KEYCODE_F1 -> TermKey.F1
    KeyEvent.KEYCODE_F2 -> TermKey.F2
    KeyEvent.KEYCODE_F3 -> TermKey.F3
    KeyEvent.KEYCODE_F4 -> TermKey.F4
    KeyEvent.KEYCODE_F5 -> TermKey.F5
    KeyEvent.KEYCODE_F6 -> TermKey.F6
    KeyEvent.KEYCODE_F7 -> TermKey.F7
    KeyEvent.KEYCODE_F8 -> TermKey.F8
    KeyEvent.KEYCODE_F9 -> TermKey.F9
    KeyEvent.KEYCODE_F10 -> TermKey.F10
    KeyEvent.KEYCODE_F11 -> TermKey.F11
    KeyEvent.KEYCODE_F12 -> TermKey.F12
    else -> null
}

internal fun termKeyForLabel(label: String): TermKey? = when (label) {
    "UP" -> TermKey.UP
    "DOWN" -> TermKey.DOWN
    "LEFT" -> TermKey.LEFT
    "RIGHT" -> TermKey.RIGHT
    "HOME" -> TermKey.HOME
    "END" -> TermKey.END
    "PGUP" -> TermKey.PAGE_UP
    "PGDN" -> TermKey.PAGE_DOWN
    "F1" -> TermKey.F1
    "F2" -> TermKey.F2
    "F3" -> TermKey.F3
    "F4" -> TermKey.F4
    "F5" -> TermKey.F5
    "F6" -> TermKey.F6
    "F7" -> TermKey.F7
    "F8" -> TermKey.F8
    "F9" -> TermKey.F9
    "F10" -> TermKey.F10
    "F11" -> TermKey.F11
    "F12" -> TermKey.F12
    else -> null
}
