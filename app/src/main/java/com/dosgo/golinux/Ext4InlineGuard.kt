package com.dosgo.golinux

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Detects and flips the ext4 INCOMPAT_INLINE_DATA bit on the shared root disk.
 *
 * gvx's ext4lite requires s_feature_incompat == 0x80d2 (GVXIP-002), which
 * includes INCOMPAT_INLINE_DATA (0x8000), but its directory parser cannot read
 * inline directories. A native Linux kernel (go-linux) seeing that bit writes
 * small directories as inline directories, which ext4lite then refuses.
 *
 * Keeping the bit clear while go-linux runs and setting it only before gvx
 * makes one ext4 image usable by both backends. Call only when neither backend
 * has the disk mounted.
 */
internal object Ext4InlineGuard {
    private const val SUPERBLOCK_BASE = 1024L
    private const val OFF_MAGIC = 0x38L     // absolute 1080
    private const val OFF_STATE = 0x3AL     // absolute 1082
    private const val OFF_INCOMPAT = 0x60L  // absolute 1120
    private const val EXT4_MAGIC = 0xEF53
    private const val INCOMPAT_INLINE_DATA = 0x8000
    private const val INCOMPAT_RECOVER = 0x0004
    private const val INCOMPAT_PROFILE = 0x00d2 // GVXIP-002 (filetype|meta_bg|extents|64bit)
    // RECOVER is a transient mount-state bit: both gvx ext4lite and the native
    // Linux kernel set it while the volume is mounted. Ignore it when checking
    // the on-disk profile, and clear it when flipping offline.
    private const val INCOMPAT_IGNORED = INCOMPAT_INLINE_DATA or INCOMPAT_RECOVER
    private const val STATE_ERROR = 0x0002

    data class Probe(
        val magic: Int,
        val incompat: Int,
        val state: Int,
        val inlineData: Boolean,
        val isGvxProfile: Boolean,
        val needsFsck: Boolean,
    )

    fun probe(file: File): Probe {
        RandomAccessFile(file, "r").use { raf ->
            if (raf.length() < SUPERBLOCK_BASE + 0x100) {
                throw IllegalStateException("共享盘过小或为空: ${file.name}")
            }
            raf.seek(SUPERBLOCK_BASE + OFF_MAGIC)
            val magic = raf.readUnsignedShortLE()
            raf.seek(SUPERBLOCK_BASE + OFF_STATE)
            val state = raf.readUnsignedShortLE()
            raf.seek(SUPERBLOCK_BASE + OFF_INCOMPAT)
            val incompat = raf.readIntLE()
            return Probe(
                magic = magic,
                incompat = incompat,
                state = state,
                inlineData = incompat and INCOMPAT_INLINE_DATA != 0,
                isGvxProfile = magic == EXT4_MAGIC && (incompat and INCOMPAT_IGNORED.inv()) == INCOMPAT_PROFILE,
                needsFsck = state and STATE_ERROR != 0,
            )
        }
    }

    /** Returns true if the bit was flipped. */
    fun ensure(file: File, wantInlineData: Boolean): Boolean {
        val p = probe(file)
        if (!p.isGvxProfile) {
            throw IllegalStateException(
                "共享盘不是 GVXIP-002 格式（magic=0x${p.magic.toString(16)}, incompat=0x${p.incompat.toString(16)}），需先迁移"
            )
        }
        val updated = if (wantInlineData) {
            (p.incompat and INCOMPAT_RECOVER.inv()) or INCOMPAT_INLINE_DATA
        } else {
            p.incompat and INCOMPAT_IGNORED.inv()
        }
        if (updated == p.incompat) return false
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(SUPERBLOCK_BASE + OFF_INCOMPAT)
            raf.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(updated).array())
            raf.fd.sync()
        }
        // 旧后端（go-linux）的收尾写回可能在关闭后异步落盘并覆盖 feature 位，回读确认写入生效。
        val after = probe(file)
        if (after.incompat != updated) {
            throw IllegalStateException(
                "共享盘 feature 位写入未生效（期望 0x${updated.toString(16)}, " +
                    "实际 0x${after.incompat.toString(16)}），可能有后端仍在写盘"
            )
        }
        return true
    }

    private fun RandomAccessFile.readUnsignedShortLE(): Int {
        val b = ByteArray(2)
        readFully(b)
        return (b[0].toInt() and 0xFF) or ((b[1].toInt() and 0xFF) shl 8)
    }

    private fun RandomAccessFile.readIntLE(): Int {
        val b = ByteArray(4)
        readFully(b)
        return (b[0].toInt() and 0xFF) or
            ((b[1].toInt() and 0xFF) shl 8) or
            ((b[2].toInt() and 0xFF) shl 16) or
            ((b[3].toInt() and 0xFF) shl 24)
    }
}
