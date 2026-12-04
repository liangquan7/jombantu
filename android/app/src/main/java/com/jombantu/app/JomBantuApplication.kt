package com.jombantu.app

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import com.jombantu.app.ui.i18n.LanguageManager
import com.jombantu.app.vault.KeystoreVaultRepository

/**
 * Initializes LanguageManager from persisted preferences before any Service
 * or Activity starts, so overlays and voice helpers always use the saved
 * language instead of the default on cold start. Also locks the password
 * vault the moment the screen turns off.
 */
class JomBantuApplication : Application() {

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                KeystoreVaultRepository.get(context).lock()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        LanguageManager.init(this)
        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
    }
}
