package com.skywatch360.gcs

import android.app.Application
import android.content.Context
import com.skywatch360.gcs.logging.EventLog
import com.skywatch360.gcs.logging.RotatingFileLogSink
import com.skywatch360.gcs.settings.SettingsStore
import org.osmdroid.config.Configuration
import java.io.File

class GcsApplication : Application() {
    lateinit var core: GcsCore
        private set
    lateinit var logSink: RotatingFileLogSink
        private set

    override fun onCreate() {
        super.onCreate()
        Configuration.getInstance().apply {
            userAgentValue = BuildConfig.APPLICATION_ID
            osmdroidBasePath = File(filesDir, "osmdroid")
            osmdroidTileCache = File(cacheDir, "osmdroid-tiles")
        }
        logSink = RotatingFileLogSink(File(filesDir, "logs"))
        core = GcsCore(
            SettingsStore(getSharedPreferences("skywatch_settings", Context.MODE_PRIVATE)),
            EventLog(sink = logSink),
            BuildConfig.ELEVATION_API_KEY,
        )
        core.start()
    }
}
