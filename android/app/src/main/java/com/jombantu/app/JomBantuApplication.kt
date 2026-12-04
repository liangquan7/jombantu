package com.jombantu.app

import android.app.Application
import com.jombantu.app.ui.i18n.LanguageManager

/**
 * Initializes LanguageManager from persisted preferences before any Service
 * or Activity starts, so overlays and voice helpers always use the saved
 * language instead of the default on cold start.
 */
class JomBantuApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        LanguageManager.init(this)
    }
}
