package com.astradeck.thor.autopilot

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.astradeck.thor.MainActivity
import com.astradeck.thor.core.*
import com.astradeck.thor.widget.CosmicOrbWidgetProvider
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

class AstraAutopilotService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var lastTopPkg: String? = null
    private var activeEmuPkg: String? = null
    private var lastBeamMs = 0L
    private var sessionStartMs = 0L
    private var sessionPeakTemp = 0f
    private var hitChargeAlert = false
    private var hitLowBatt = false
    private var hitBreak = false
    private var lastThermalMs = 0L

    override fun onCreate() {
        super.onCreate()
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(NotificationChannel(CH_ID, "AstraDeck Autopilot", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        mgr.createNotificationChannel(NotificationChannel(AL_ID, "AstraDeck Alerts", NotificationManager.IMPORTANCE_DEFAULT))
        startForeground(NOTIF_ID, buildNotif("Radar & Auto-Vault standing by"))
        val prefs = AstraPrefs(this)
        scope.launch {
            while (isActive) {
                if (prefs.isAutopilotEnabled()) {
                    val t = ThorSystemBridge.readTelemetry(this@AstraAutopilotService)
                    if (activeEmuPkg != null && t.batteryTempC > sessionPeakTemp) sessionPeakTemp = t.batteryTempC
                    val brk = prefs.getSessionBreakMinutes()
                    if (brk > 0 && activeEmuPkg != null && sessionStartMs > 0L && !hitBreak && System.currentTimeMillis() - sessionStartMs >= brk * 60_000L) {
                        hitBreak = true; postAlert("✦ $brk min session reached — quick break time!")
                    }
                    if (t.isCharging) {
                        hitLowBatt = false
                        val tgt = prefs.getChargeAlertPercent()
                        if (tgt > 0 && t.batteryPercent >= tgt && !hitChargeAlert) { hitChargeAlert = true; postAlert("✦ Battery at ${t.batteryPercent}% — unplug or check charge limit") }
                    } else {
                        hitChargeAlert = false
                        if (t.batteryPercent in 1..15 && activeEmuPkg != null && !hitLowBatt) {
                            hitLowBatt = true; postAlert("⚠ Low Battery (${t.batteryPercent}%) — Save game & plug in!")
                            val srcs = prefs.getVaultSourceFolders(); val dest = prefs.getVaultDestinationUri()
                            if (prefs.isAutoBackupOnExitEnabled() && srcs.isNotEmpty() && !dest.isNullOrBlank()) runBackup(prefs, srcs, dest, "LowBatt")
                        }
                    }
                    if (t.batteryTempC >= 42.0f && System.currentTimeMillis() - lastThermalMs > 600_000L) {
                        lastThermalMs = System.currentTimeMillis(); postAlert("⚠ Temp ${String.format(Locale.US, "%.1f°C", t.batteryTempC)} — check AYN Smart Fan")
                    }
                    if (ThorSystemBridge.hasUsageAccess(this@AstraAutopilotService)) {
                        val top = ThorSystemBridge.detectForegroundPackage(this@AstraAutopilotService)
                        val p = AppRegistry.findByPackage(top)
                        WakeLockScrapeGuard.setActive(this@AstraAutopilotService, prefs.isScrapeGuardAutoEnabled() && (p?.id == "cocoon" || p?.id == "gamenative"))
                        if (top != null && top != lastTopPkg) { handleTransition(prefs, top, t.batteryTempC); lastTopPkg = top }
                    }
                }
                delay(3000L)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    private suspend fun handleTransition(prefs: AstraPrefs, cur: String, temp: Float) {
        val prof = AppRegistry.findByPackage(cur); val isLauncher = cur in AppRegistry.launcherPackages
        if (cur in AppRegistry.updaterPackages && prefs.isAutoBackupOnExitEnabled()) {
            val srcs = prefs.getVaultSourceFolders(); val dest = prefs.getVaultDestinationUri()
            if (srcs.isNotEmpty() && !dest.isNullOrBlank() && System.currentTimeMillis() - prefs.getLastBackupTimestamp() >= 3600_000L) runBackup(prefs, srcs, dest, "PreUpdate")
        }
        if (activeEmuPkg != null && cur != activeEmuPkg && !isLauncher && sessionStartMs > 0L) {
            val prev = AppRegistry.findByPackage(activeEmuPkg)
            val mins = ((System.currentTimeMillis() - sessionStartMs) / 60_000L).toInt().coerceAtLeast(1)
            prefs.appendSessionLog(SessionLogEntry(prev?.displayName ?: "Session", mins, sessionPeakTemp, System.currentTimeMillis())); sessionStartMs = 0L
        }
        if (prof != null && !isLauncher) {
            activeEmuPkg = cur; prefs.setLastPlayed(cur, prof.displayName); sessionStartMs = System.currentTimeMillis(); sessionPeakTemp = temp; hitBreak = false
            if (prefs.isAutoDndEnabled()) ThorSystemBridge.setGamingDnd(this, true)
            if (prof.id !in AppRegistry.dualScreenNativeIds && prefs.isAutoBeamEnabled() && ThorSystemBridge.getSecondaryDisplay(this) != null && System.currentTimeMillis() - lastBeamMs > 8000L) {
                lastBeamMs = System.currentTimeMillis()
                if (ThorSystemBridge.canDrawOverlays(this)) withContext(Dispatchers.Main) { ThorSystemBridge.launchBottomDeck(this@AstraAutopilotService) }
                else { updateNotif("Tap to beam AstraDeck for ${prof.displayName}", true); return }
            }
            updateNotif("Radar Locked: ${prof.displayName}")
        }
        if (isLauncher && activeEmuPkg != null) {
            val exited = AppRegistry.findByPackage(activeEmuPkg); activeEmuPkg = null; hitBreak = false
            if (prefs.isAutoDndEnabled()) ThorSystemBridge.setGamingDnd(this, false)
            if (sessionStartMs > 0L) {
                val mins = ((System.currentTimeMillis() - sessionStartMs) / 60_000L).toInt().coerceAtLeast(1)
                prefs.appendSessionLog(SessionLogEntry(exited?.displayName ?: "Session", mins, sessionPeakTemp, System.currentTimeMillis())); sessionStartMs = 0L
            }
            if (prefs.isAutoBackupOnExitEnabled()) {
                val srcs = prefs.getVaultSourceFolders(); val dest = prefs.getVaultDestinationUri(); val lastTs = prefs.getLastBackupTimestamp()
                if (srcs.isNotEmpty() && !dest.isNullOrBlank() && System.currentTimeMillis() - lastTs >= 20 * 60_000L) {
                    delay(4000L)
                    if (withContext(Dispatchers.IO) { VaultEngine.hasSavesChangedSince(this@AstraAutopilotService, srcs, lastTs) }) runBackup(prefs, srcs, dest, "Auto_${exited?.id ?: "Exit"}")
                }
            }
        }
    }

    private suspend fun runBackup(prefs: AstraPrefs, srcs: List<VaultFolderEntry>, dest: String, tag: String) {
        updateNotif("Auto-Vaulting ($tag)...")
        withContext(Dispatchers.IO) {
            VaultEngine.createCryoSnapshot(this@AstraAutopilotService, srcs, dest, tag).onSuccess { r ->
                VaultEngine.pruneOldSnapshots(this@AstraAutopilotService, dest, 10)
                val stamp = SimpleDateFormat("MMM d HH:mm", Locale.getDefault()).format(Date(r.timestamp))
                prefs.setLastBackupTimestamp(r.timestamp); prefs.setLastBackupLabel("$stamp (${VaultEngine.formatBytes(r.sizeBytes)})")
                CosmicOrbWidgetProvider.refreshAll(this@AstraAutopilotService); updateNotif("Auto-Vault Saved: ${r.fileName}")
            }
        }
    }

    private fun buildNotif(text: String, beam: Boolean = false): Notification {
        val (bi, bo) = ThorSystemBridge.buildBottomDeckIntent(this)
        val pi = if (beam) PendingIntent.getActivity(this, 10, bi, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE, bo.toBundle())
        else PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CH_ID).setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("✦ AstraDeck Autopilot").setContentText(text).setContentIntent(pi).setOngoing(true).setSilent(true).build()
    }
    private fun updateNotif(t: String, beam: Boolean = false) = getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotif(t, beam))
    private fun postAlert(t: String) = getSystemService(NotificationManager::class.java).notify(AL_NOTIF_ID,
        NotificationCompat.Builder(this, AL_ID).setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("✦ Nova Alert").setContentText(t).setAutoCancel(true).build())

    override fun onDestroy() { WakeLockScrapeGuard.setActive(this, false); scope.cancel(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CH_ID = "astradeck_autopilot"; private const val AL_ID = "astradeck_alerts"
        private const val NOTIF_ID = 7701; private const val AL_NOTIF_ID = 7702
        fun start(c: Context) { runCatching { c.startForegroundService(Intent(c, AstraAutopilotService::class.java)) } }
        fun stop(c: Context) { runCatching { c.stopService(Intent(c, AstraAutopilotService::class.java)) } }
    }
}

class ChargingVaultWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val prefs = AstraPrefs(applicationContext); if (!prefs.isAutopilotEnabled()) return Result.success()
        if (prefs.isNightlySweepEnabled()) prefs.getRomsRootUri()?.let { r -> val j = CosmicSweepCleaner.scanJunk(applicationContext, r); if (j.isNotEmpty()) CosmicSweepCleaner.deleteItems(applicationContext, j) }
        val srcs = prefs.getVaultSourceFolders(); val dest = prefs.getVaultDestinationUri()
        if (srcs.isEmpty() || dest.isNullOrBlank()) return Result.success()
        val lastTs = prefs.getLastBackupTimestamp()
        if (System.currentTimeMillis() - lastTs < 12 * 3600_000L || !VaultEngine.hasSavesChangedSince(applicationContext, srcs, lastTs)) return Result.success()
        VaultEngine.createCryoSnapshot(applicationContext, srcs, dest, "NightlyCharge").onSuccess { r ->
            VaultEngine.pruneOldSnapshots(applicationContext, dest, 10)
            val stamp = SimpleDateFormat("MMM d HH:mm", Locale.getDefault()).format(Date(r.timestamp))
            prefs.setLastBackupTimestamp(r.timestamp); prefs.setLastBackupLabel("$stamp (${VaultEngine.formatBytes(r.sizeBytes)})")
            CosmicOrbWidgetProvider.refreshAll(applicationContext)
        }
        return Result.success()
    }
    companion object {
        fun schedule(c: Context) {
            val req = PeriodicWorkRequestBuilder<ChargingVaultWorker>(12, TimeUnit.HOURS).setConstraints(Constraints.Builder().setRequiresCharging(true).build()).build()
            WorkManager.getInstance(c).enqueueUniquePeriodicWork("astradeck_charging_vault", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && AstraPrefs(context).isAutopilotEnabled()) {
            ChargingVaultWorker.schedule(context); AstraAutopilotService.start(context)
        }
    }
}

class AstraQuickTileService : TileService() {
    override fun onStartListening() { super.onStartListening(); qsTile?.apply { state = Tile.STATE_ACTIVE; label = "AstraDeck Bottom"; updateTile() } }
    override fun onClick() {
        super.onClick()
        val (i, o) = ThorSystemBridge.buildBottomDeckIntent(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) startActivityAndCollapse(PendingIntent.getActivity(this, 22, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE, o.toBundle()))
        else @Suppress("DEPRECATION") startActivityAndCollapse(i)
    }
}
