package com.jombantu.app.vault

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.security.MessageDigest

/**
 * Copies a password to the clipboard as a SENSITIVE clip (Android 13+ masks it
 * as dots in the keyboard/clipboard preview) and automatically clears the
 * clipboard 60 seconds later ONLY when we can positively verify via SHA-256
 * that it still holds the exact password we copied — never blind-clearing a
 * newer item the user copied while JomBantu was in the background (Android 10+
 * restricts background clipboard access and listener callbacks). Returning to
 * JomBantu after 60s also triggers a foreground verification sweep.
 */
object ClipboardSafetyHelper {

    private const val CLEAR_DELAY_MS = 60_000L

    private val handler = Handler(Looper.getMainLooper())
    private var pendingClear: Runnable? = null
    private var lastCopiedHash: ByteArray? = null
    private var lastCopiedAtMs: Long = 0L

    fun copyPassword(context: Context, password: String, toastMessage: String? = null) {
        val clipboard = context.applicationContext
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

        lastCopiedHash = sha256(password)
        lastCopiedAtMs = System.currentTimeMillis()

        val clip = ClipData.newPlainText("password", password)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = android.os.PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        clipboard.setPrimaryClip(clip)

        toastMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
        }

        scheduleAutoClear(clipboard)
    }

    /**
     * Called when JomBantu regains window focus (e.g. MainActivity.onWindowFocusChanged):
     * if >= 60s have elapsed since copying a password and the clipboard STILL
     * matches our password's SHA-256 hash, wipe it immediately.
     */
    fun clearIfExpiredAndStillOurs(context: Context) {
        val expected = lastCopiedHash ?: return
        if (System.currentTimeMillis() - lastCopiedAtMs < CLEAR_DELAY_MS) return
        val clipboard = context.applicationContext
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        tryClearIfHashMatches(clipboard, expected)
    }

    private fun scheduleAutoClear(clipboard: ClipboardManager) {
        pendingClear?.let { handler.removeCallbacks(it) }
        val clear = Runnable {
            val expected = lastCopiedHash ?: return@Runnable
            tryClearIfHashMatches(clipboard, expected)
        }
        pendingClear = clear
        handler.postDelayed(clear, CLEAR_DELAY_MS)
    }

    private fun tryClearIfHashMatches(clipboard: ClipboardManager, expected: ByteArray) {
        runCatching {
            val clip = clipboard.primaryClip ?: return
            val current = clip
                .takeIf { it.description.hasMimeType("text/plain") && it.itemCount > 0 }
                ?.getItemAt(0)?.text?.toString()
            if (current != null && MessageDigest.isEqual(expected, sha256(current))) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    clipboard.clearPrimaryClip()
                } else {
                    clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                }
                lastCopiedHash = null
                lastCopiedAtMs = 0L
            } else {
                // Clipboard is readable and already holds something else — stop tracking.
                lastCopiedHash = null
                lastCopiedAtMs = 0L
            }
        }
    }

    private fun sha256(text: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
}
