package com.buildingscanner.app

import android.app.Application
import com.buildingscanner.app.ai.ScanAi
import com.buildingscanner.app.data.ScanStore
import com.buildingscanner.app.data.Settings

/** Holds the few objects every screen shares. */
class App : Application() {
    lateinit var settings: Settings
        private set
    lateinit var store: ScanStore
        private set
    lateinit var ai: ScanAi
        private set

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        store = ScanStore(this)
        store.removeUnfinished()
        store.refresh()
        ai = ScanAi(store, settings)
    }
}
