package com.skywatch360.gcs

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.skywatch360.gcs.logging.LogCategory
import com.skywatch360.gcs.mavlink.CommandRecord
import com.skywatch360.gcs.mavlink.CopterMode
import com.skywatch360.gcs.settings.AppSettings
import com.skywatch360.gcs.ui.MainScreen
import com.skywatch360.gcs.ui.theme.SkyWatchTheme
import com.skywatch360.gcs.core.LatLon
import com.skywatch360.gcs.missions.WaypointFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val gcs = app as GcsApplication
    val core: GcsCore = gcs.core
    val snapshot = core.snapshot
    val logEntries = core.log.entries
    val settings = core.settings

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    /** Shows an operator message (e.g. why a button cannot be used right now). */
    fun notify(message: String) {
        _toast.value = message
    }

    fun clearToast() {
        _toast.value = null
    }

    private fun report(r: CommandRecord) {
        _toast.value = "${r.label}: ${r.outcome}" + if (r.detail.isNotBlank()) " (${r.detail})" else ""
    }

    fun setMode(mode: CopterMode, label: String) = viewModelScope.launch { report(core.setMode(mode, label)) }
    fun enableFollow() = viewModelScope.launch { _toast.value = core.enableFollow()?.let { "Follow refused: $it" } ?: "Follow ACTIVE – monitor the aircraft" }
    fun arm(arm: Boolean) = viewModelScope.launch {
        _toast.value = core.arm(arm)?.let { "${if (arm) "ARM" else "DISARM"} refused: $it" } ?: if (arm) "ARMED (accepted by vehicle)" else "DISARMED (accepted by vehicle)"
    }
    fun motorTest(motor: Int, count: Int, throttlePct: Double, seconds: Double) = viewModelScope.launch {
        _toast.value = core.motorTest(motor, count, throttlePct, seconds)?.let { "MOTOR TEST not run: $it" } ?: "MOTOR TEST ACCEPTED by autopilot — motors A→D spin in sequence"
    }
    fun takeoff(altM: Double) = viewModelScope.launch {
        _toast.value = core.takeoff(altM)?.let { "TAKEOFF refused: $it" } ?: "TAKEOFF to %.0f m accepted — watch the climb".format(altM)
    }
    fun flyTo(p: LatLon, altM: Double) = viewModelScope.launch {
        _toast.value = core.flyTo(p, altM)?.let { "FLY TO refused: $it" } ?: "FLY TO sent (%.0f m) — no ACK in MAVLink, watch the map".format(altM)
    }
    fun uploadPlannedMission() = viewModelScope.launch {
        _toast.value = core.uploadPlannedMission()?.let { "Mission upload failed: $it" } ?: "Planned mission uploaded and accepted by vehicle"
    }
    fun stopFollow() = core.stopFollow()
    fun acknowledgeFollow() = core.acknowledgeFollow()
    fun downloadMission() = viewModelScope.launch { core.downloadMission() }
    fun uploadMission() = viewModelScope.launch { core.uploadMission() }
    fun updateSettings(s: AppSettings) = core.updateSettings(s)

    /** Reads a Mission Planner / QGC "QGC WPL 110" file chosen with the Android file picker. */
    fun importMission(uri: Uri) = viewModelScope.launch {
        val ctx = getApplication<Application>()
        val name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val text = ctx.contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() }
                    ?: error("cannot open file")
                WaypointFile.parse(text)
            }
        }
        result.onSuccess { core.missions.load(it, name); _toast.value = "Loaded ${it.size} items from $name. Check validation, then UPLOAD." }
            .onFailure { core.missions.reportError("Import failed: ${it.message}"); _toast.value = "Import failed: ${it.message}" }
    }

    /** EXPORT button: hands the log files to the Android share dialog and reports the result. */
    fun exportLogs(onShare: (Intent) -> Unit) {
        _toast.value = try {
            val files = gcs.logSink.logFiles()
            val intent = exportLogsIntent()
            if (intent == null) {
                "Log export failed: no log file has been written yet"
            } else {
                onShare(intent)
                "Log export: ${files.size} file(s) (%.0f kB) passed to the share dialog".format(files.sumOf { it.length() } / 1024.0)
            }
        } catch (e: Exception) {
            core.log.warn(com.skywatch360.gcs.logging.LogCategory.APP, "Log export failed: ${e.message}")
            "Log export failed: ${e.message}"
        }
    }

    fun exportLogsIntent(): Intent? {
        val files = gcs.logSink.logFiles().ifEmpty { return null }
        val ctx = getApplication<Application>()
        val uris = ArrayList(files.map { FileProvider.getUriForFile(ctx, "${ctx.packageName}.logs", File(it.path)) })
        return Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "text/plain"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}

class MainActivity : ComponentActivity() {
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            SkyWatchTheme {
                MainScreen(onShare = { startActivity(Intent.createChooser(it, "Export SKYWATCH logs")) })
            }
        }
    }

    /**
     * Keeps the Wi-Fi radio out of power-save while the GCS is in front. In power-save the radio
     * sleeps between beacons and buffers or drops incoming UDP, which shows up as bursts of lost
     * telemetry. The multicast lock lets broadcast/multicast MAVLink through on devices that filter it.
     */
    override fun onResume() {
        super.onResume()
        val wm = applicationContext.getSystemService(WIFI_SERVICE) as? WifiManager ?: return
        val log = (application as GcsApplication).core.log
        try {
            if (wifiLock == null) {
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm.createWifiLock(mode, "skywatch:telemetry").apply { setReferenceCounted(false) }
            }
            if (multicastLock == null) multicastLock = wm.createMulticastLock("skywatch:mavlink").apply { setReferenceCounted(false) }
            wifiLock?.acquire()
            multicastLock?.acquire()
            log.info(LogCategory.APP, "Wi-Fi low-latency lock and multicast lock held while the app is in front")
        } catch (e: RuntimeException) {
            log.warn(LogCategory.APP, "Could not take Wi-Fi lock: ${e.message}")
        }
    }

    override fun onPause() {
        wifiLock?.takeIf { it.isHeld }?.release()
        multicastLock?.takeIf { it.isHeld }?.release()
        super.onPause()
    }
}
