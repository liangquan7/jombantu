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
 * clipboard 60 seconds later so passwords never linger.
 *
 * The auto-clear only wipes the clipboard when it still contains the exact
 * password we copied (compared via SHA-256 — plaintext is never retained),
 * so anything the user copied in the meantime is left untouched.
 */
object ClipboardSafetyHelper {

    private const val CLEAR_DELAY_MS = 60_000L

    private val handler = Handler(Looper.getMainLooper())
    private var pendingClear: Runnable? = null
    private var lastCopiedHash: ByteArray? = null

    fun copyPassword(context: Context, password: String, toastMessage: String? = null) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

        val clip = ClipData.newPlainText("password", password)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = android.os.PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        lastCopiedHash = sha256(password)
        clipboard.setPrimaryClip(clip)

        toastMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
        }

        scheduleAutoClear(clipboard)
    }

    private fun scheduleAutoClear(clipboard: ClipboardManager) {
        pendingClear?.let { handler.removeCallbacks(it) }
        val clear = Runnable {
            val expected = lastCopiedHash
            if (expected != null) {
                // Android 10+ restricts background clipboard access — any read
                // or write here can throw, and an uncaught exception on the
                // Main thread would crash the whole app.
                runCatching {
                    // Best-effort clear: ONLY wipe the clipboard when we can
                    // positively verify it still holds the exact password we
                    // copied. Never clear when primaryClip is null (backgrounded
                    // or unreadable) or non-text (e.g., an image/URI the user
                    // copied afterwards).
                    val current = clipboard.primaryClip
                        ?.takeIf { it.description.hasMimeType("text/plain") && it.itemCount > 0 }
                        ?.getItemAt(0)?.text?.toString()
                    val stillOurs = current != null &&
                        MessageDigest.isEqual(expected, sha256(current))
                    if (stillOurs) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            clipboard.clearPrimaryClip()
                        } else {
                            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                        }
                        lastCopiedHash = null
                    }
                }
            }
        }
        pendingClear = clear
        handler.postDelayed(clear, CLEAR_DELAY_MS)
    }

    private fun sha256(text: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
}
