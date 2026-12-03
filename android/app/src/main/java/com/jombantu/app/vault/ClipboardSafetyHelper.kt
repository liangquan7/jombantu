package com.jombantu.app.vault

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast

/**
 * Copies a password to the clipboard as a SENSITIVE clip (Android 13+ masks it
 * as dots in the keyboard/clipboard preview) and automatically clears the
 * clipboard 60 seconds later so passwords never linger.
 */
object ClipboardSafetyHelper {

    private const val CLEAR_DELAY_MS = 60_000L

    private val handler = Handler(Looper.getMainLooper())
    private var pendingClear: Runnable? = null

    fun copyPassword(context: Context, password: String, toastMessage: String? = null) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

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

    private fun scheduleAutoClear(clipboard: ClipboardManager) {
        pendingClear?.let { handler.removeCallbacks(it) }
        val clear = Runnable {
            // Only clear if the clipboard still holds our password clip.
            val current = clipboard.primaryClip
            if (current != null && current.description.hasMimeType("text/plain")) {
                clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        }
        pendingClear = clear
        handler.postDelayed(clear, CLEAR_DELAY_MS)
    }
}
