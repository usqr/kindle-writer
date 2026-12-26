package com.kindlewriter

import android.app.Application

/** Loads saved settings before any activity or service runs. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
    }
}
