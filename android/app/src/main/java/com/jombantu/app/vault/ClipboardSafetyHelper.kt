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
    private var clipReplacedByUser = false
    private var ignoreNextSelfChange = false
    private var activeClipboard: ClipboardManager? = null
    private var clipListener: ClipboardManager.OnPrimaryClipChangedListener? = null

    fun copyPassword(context: Context, password: String, toastMessage: String? = null) {
        val clipboard = context.applicationContext
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

        detachListener()
        clipReplacedByUser = false
        ignoreNextSelfChange = true
        lastCopiedHash = sha256(password)

        val listener = ClipboardManager.OnPrimaryClipChangedListener {
            if (ignoreNextSelfChange) {
                ignoreNextSelfChange = false
                return@OnPrimaryClipChangedListener
            }
            // User copied something else before the 60s timer elapsed — never
            // overwrite their newer clipboard item.
            clipReplacedByUser = true
            lastCopiedHash = null
            detachListener()
        }
        activeClipboard = clipboard
        clipListener = listener
        runCatching { clipboard.addPrimaryClipChangedListener(listener) }

        val clip = ClipData.newPlainText("password", password)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = android.os.PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        clipboard.setPrimaryClip(clip)
        // Guard against OEM builds that do not synchronously invoke the
        // listener on our own setPrimaryClip call.
        handler.post { ignoreNextSelfChange = false }

        toastMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
        }

        scheduleAutoClear(clipboard)
    }

    private fun scheduleAutoClear(clipboard: ClipboardManager) {
        pendingClear?.let { handler.removeCallbacks(it) }
        val clear = Runnable {
            val expected = lastCopiedHash
            if (expected != null && !clipReplacedByUser) {
                // Android 10+ returns null for primaryClip while backgrounded;
                // combine positive hash matching (when readable) with our
                // OnPrimaryClipChangedListener so passwords still clear after
                // 60s even when the user switched to another app to paste, while
                // never clobbering anything newer the user copied.
                runCatching {
                    val clip = clipboard.primaryClip
                    val shouldClear = if (clip != null) {
                        val current = clip
                            .takeIf { it.description.hasMimeType("text/plain") && it.itemCount > 0 }
                            ?.getItemAt(0)?.text?.toString()
                        current != null && MessageDigest.isEqual(expected, sha256(current))
                    } else {
                        !clipReplacedByUser
                    }
                    if (shouldClear) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            clipboard.clearPrimaryClip()
                        } else {
                            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                        }
                    }
                }
            }
            lastCopiedHash = null
            detachListener()
        }
        pendingClear = clear
        handler.postDelayed(clear, CLEAR_DELAY_MS)
    }

    private fun detachListener() {
        val cb = activeClipboard
        val l = clipListener
        if (cb != null && l != null) {
            runCatching { cb.removePrimaryClipChangedListener(l) }
        }
        activeClipboard = null
        clipListener = null
    }

    private fun sha256(text: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
}
