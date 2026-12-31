package com.astradeck.thor.core

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.os.StatFs
import android.provider.Settings
import android.view.Display
import android.view.KeyEvent
import androidx.documentfile.provider.DocumentFile
import com.astradeck.thor.BottomDeckActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.text.SimpleDateFormat
import java.util.*
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class AstraTab(val label: String) { PLAY("Play"), NOVA("Nova"), SYSTEM("System") }
enum class NovaMood { SERENE, HYPER_GAMING, THERMAL_ALERT, SCRAPE_GUARD, VAULT_CELEBRATE }
data class HotkeyBinding(val action: String, val combo: String)
data class AppProfile(val id: String, val displayName: String, val category: String, val packageNames: List<String>, val defaultSaveHint: String, val hotkeys: List<HotkeyBinding>, val proTip: String)
data class ThorTelemetry(val batteryPercent: Int, val batteryTempC: Float, val isCharging: Boolean, val internalFreeGb: Float, val freeRamGb: Float, val hasSecondaryDisplay: Boolean, val secondaryResolution: String)
data class LiveRadarState(val telemetry: ThorTelemetry, val topPackage: String?, val isDndActive: Boolean, val lastBackupTs: Long)
data class GameNativeNote(val id: String, val gameTitle: String, val store: String, val protonOrWine: String, val driver: String, val fpsAndSettings: String, val notes: String, val updatedAt: Long)
data class MissionItem(val id: String, val gameName: String, val task: String, val completed: Boolean)
data class VaultFolderEntry(val uriString: String, val label: String, val subPath: String? = null)
data class VaultBackupRecord(val fileName: String, val uriString: String, val timestamp: Long, val sizeBytes: Long)
data class StorageHogItem(val name: String, val sizeBytes: Long, val isDirectory: Boolean)
data class CocoonAuditFinding(val folderName: String, val issue: String, val suggestedFix: String, val canAutoRenameTo: String? = null)
data class JunkFileFinding(val fileName: String, val uriString: String, val sizeBytes: Long, val reason: String)
data class SessionLogEntry(val appName: String, val durationMinutes: Int, val peakTempC: Float, val timestamp: Long)

object AstraLiveBus {
    private val _state = MutableStateFlow<LiveRadarState?>(null)
    val state: StateFlow<LiveRadarState?> = _state
    fun publish(s: LiveRadarState) { _state.value = s }
}

object AppRegistry {
    val launcherPackages = setOf("rip.moth.cocoonshell", "com.android.launcher3", "com.odin.launcher", "com.magneticchen.daijishou", "org.es_de.frontend", "com.jarngreipr.launcher")
    val updaterPackages = setOf("dev.imranr.obtainium", "com.android.vending")
    val dualScreenNativeIds = setOf("azahar", "melonds", "cemu")

    val profiles = listOf(
        AppProfile("gamenative", "GameNative (PC)", "PC / Proton", listOf("app.gamenative", "app.gamenative.plus"), "CustomGames/ or container prefix",
            listOf(HotkeyBinding("HUD / Pause", "Back / Start+Sel"), HotkeyBinding("Keyboard", "Overlay Toggle"), HotkeyBinding("Tweaks", "Long-press -> Edit"), HotkeyBinding("Cocoon Stub", "steam_appid.txt + .steam")),
            "Use Nova -> Sync PC Folder to import your CustomGames configs in 1 tap."),
        AppProfile("cocoon", "CocoonFE", "Launcher", listOf("rip.moth.cocoonshell"), "Settings -> Backup Database",
            listOf(HotkeyBinding("Options", "Y or Long-Press"), HotkeyBinding("Swap Screen", "X on Dock Icon"), HotkeyBinding("Add Widget", "Edit Grid -> Widget")),
            "Pin AstraDeck's Cosmic Orb Widget to Cocoon for 1-tap Bottom OLED launch."),
        AppProfile("retroarch", "RetroArch", "Multi-System", listOf("com.retroarch", "com.retroarch.aarch64"), "/RetroArch/saves & states",
            listOf(HotkeyBinding("Quick Menu", "L3 + R3 / Select+X"), HotkeyBinding("Save / Load", "Hotkey + R1 / L1"), HotkeyBinding("Fast Forward", "Hotkey + R2")),
            "Use System -> Vault -> Auto-Find Saves on /RetroArch."),
        AppProfile("azahar", "Azahar (3DS)", "Nintendo 3DS", listOf("io.github.lime3ds.android", "org.azahar_emu.azahar"), "Azahar / sdmc/Nintendo 3DS",
            listOf(HotkeyBinding("Swap Screens", "Mapped Trigger"), HotkeyBinding("Quick Save", "Pause -> Save State")),
            "Autopilot yields the bottom OLED so 3DS touch gameplay stays clear."),
        AppProfile("melonds", "melonDS (DS)", "Nintendo DS", listOf("me.magnum.melonds", "me.magnum.melonds.nightly"), "ROMs/NDS (.dsv / .sav)",
            listOf(HotkeyBinding("Fast Forward", "Mapped Shoulder"), HotkeyBinding("Swap Screens", "Mapped Hotkey")),
            "Autopilot yields the bottom screen automatically for DS touch gameplay."),
        AppProfile("dolphin", "Dolphin (GC/Wii)", "GameCube / Wii", listOf("org.dolphinemu.dolphinemu"), "Dolphin / GC & Wii",
            listOf(HotkeyBinding("Quick Menu", "Back Button"), HotkeyBinding("Save / Load", "Menu -> Save States")),
            "Use Vulkan + Turnip on heavy Wii titles if OpenGL stutters."),
        AppProfile("armsx2", "ARMSX2 / NetherSX2 (PS2)", "PlayStation 2", listOf("com.armsx2", "come.nanodata.armsx2", "xyz.aethersx2.android"), "memcards/ in PS2 folder",
            listOf(HotkeyBinding("Pause Menu", "Back Button"), HotkeyBinding("Fast Forward", "Mapped L3 / R3")),
            "Autopilot auto-snapshots saves before Obtainium/Store updates."),
        AppProfile("cemu", "Cemu / WatermelonU", "Wii U", listOf("info.cemu.Cemu", "info.cemu.cemu", "info.cemu.cemu.watermelonu"), "mlc01/usr/save/",
            listOf(HotkeyBinding("GamePad Toggle", "Mapped Tab"), HotkeyBinding("Graphics Packs", "Long-press -> Edit")),
            "Autopilot yields the bottom screen cleanly for Wii U GamePad layouts."),
        AppProfile("eden", "Eden / Citron (Switch)", "Switch", listOf("dev.eden.eden_emulator", "dev.legacy.eden_emulator", "org.citron.citron_emu", "org.sudachi.sudachi_emu"), "nand/user/save/",
            listOf(HotkeyBinding("Overlay Menu", "Back Button"), HotkeyBinding("GPU Driver", "Long-press -> Driver")),
            "Watch Free RAM & Temp in the top bar while tuning Switch titles."),
        AppProfile("ppsspp", "PPSSPP (PSP)", "PSP", listOf("org.ppsspp.ppsspp", "org.ppsspp.ppssppgold"), "/PSP/SAVEDATA & STATE",
            listOf(HotkeyBinding("Pause Menu", "Back Button"), HotkeyBinding("Alt Speed", "Mapped Trigger")),
            "Auto-Find Saves on /PSP grabs SAVEDATA & PPSSPP_STATE together."),
        AppProfile("duckstation", "DuckStation (PS1)", "PS1", listOf("com.github.stenzek.duckstation"), "memcards & savestates",
            listOf(HotkeyBinding("Quick Menu", "Back / L3+R3"), HotkeyBinding("Fast Forward", "Mapped Trigger")),
            "Enable PGXP geometry correction for crisp 3D PS1."),
        AppProfile("vita3k", "Vita3K (PS Vita)", "PS Vita", listOf("org.vita3k.emulator"), "ux0/user/00/savedata/",
            listOf(HotkeyBinding("Back / Touch", "Rear Touch Toggle")),
            "Keep Turnip drivers updated via Obtainium for best Vita compatibility."),
        AppProfile("flycast", "Flycast (DC)", "Dreamcast", listOf("com.flycast.emulator"), "vmu_save_*.bin",
            listOf(HotkeyBinding("Quick Menu", "Back Button")),
            "Widescreen hacks look crisp on the 6\" 1080p top OLED."),
        AppProfile("mupen", "Mupen64Plus FZ", "N64", listOf("org.mupen64plusae.v3.fzurita", "org.mupen64plusae.v3.fzurita.pro"), "mupen64plus-fz / GameData",
            listOf(HotkeyBinding("Pause Menu", "Back Button")),
            "Use GlideN64 Very Accurate profile for tricky N64 effects.")
    )

    val ecosystemTools = listOf(
        "Syncthing" to "com.nutomic.syncthingandroid", "Syncthing-Fork" to "com.github.catfriend1.syncthingandroid",
        "Clustertune" to "com.clustertune.app", "Better Dual Screen" to "com.betterdualscreen.assistant",
        "Megingiard" to "com.megingiard.app", "Obtainium" to "dev.imranr.obtainium"
    )

    fun findByPackage(pkg: String?): AppProfile? =
        if (pkg.isNullOrBlank()) null else profiles.firstOrNull { p -> p.packageNames.any { it.equals(pkg, true) } }
}

class AstraPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("astradeck_cosmic_store", Context.MODE_PRIVATE)
    fun isAutopilotEnabled() = prefs.getBoolean("autopilot_enabled", true)
    fun setAutopilotEnabled(v: Boolean) = prefs.edit().putBoolean("autopilot_enabled", v).apply()
    fun isAutoBeamEnabled() = prefs.getBoolean("auto_beam_enabled", true)
    fun setAutoBeamEnabled(v: Boolean) = prefs.edit().putBoolean("auto_beam_enabled", v).apply()
    fun isAutoBackupOnExitEnabled() = prefs.getBoolean("auto_backup_exit", true)
    fun setAutoBackupOnExitEnabled(v: Boolean) = prefs.edit().putBoolean("auto_backup_exit", v).apply()
    fun isAutoDndEnabled() = prefs.getBoolean("auto_dnd_enabled", true)
    fun setAutoDndEnabled(v: Boolean) = prefs.edit().putBoolean("auto_dnd_enabled", v).apply()
    fun isScrapeGuardAutoEnabled() = prefs.getBoolean("scrape_guard_auto", true)
    fun setScrapeGuardAutoEnabled(v: Boolean) = prefs.edit().putBoolean("scrape_guard_auto", v).apply()
    fun isNightlySweepEnabled() = prefs.getBoolean("nightly_sweep", true)
    fun setNightlySweepEnabled(v: Boolean) = prefs.edit().putBoolean("nightly_sweep", v).apply()
    fun isEcoDeckMode() = prefs.getBoolean("eco_deck_mode", false)
    fun setEcoDeckMode(v: Boolean) = prefs.edit().putBoolean("eco_deck_mode", v).apply()
    fun getAutoOledShieldSeconds() = prefs.getInt("auto_oled_seconds", 90)
    fun setAutoOledShieldSeconds(s: Int) = prefs.edit().putInt("auto_oled_seconds", s).apply()
    fun getChargeAlertPercent() = prefs.getInt("charge_alert_pct", 85)
    fun setChargeAlertPercent(p: Int) = prefs.edit().putInt("charge_alert_pct", p).apply()
    fun getSessionBreakMinutes() = prefs.getInt("break_timer_mins", 0)
    fun setSessionBreakMinutes(m: Int) = prefs.edit().putInt("break_timer_mins", m).apply()
    fun getDimForProfile(id: String) = prefs.getFloat("dim_$id", -1f)
    fun setDimForProfile(id: String, lvl: Float) = prefs.edit().putFloat("dim_$id", lvl).apply()
    fun getLastBackupTimestamp() = prefs.getLong("last_backup_ts", 0L)
    fun setLastBackupTimestamp(ts: Long) = prefs.edit().putLong("last_backup_ts", ts).apply()
    fun getLastBackupLabel() = prefs.getString("last_backup_label", "Never") ?: "Never"
    fun setLastBackupLabel(lbl: String) = prefs.edit().putString("last_backup_label", lbl).apply()
    fun getLastPlayedPkg(): String? = prefs.getString("last_played_pkg", null)
    fun getLastPlayedName(): String? = prefs.getString("last_played_name", null)
    fun setLastPlayed(pkg: String, name: String) { prefs.edit().putString("last_played_pkg", pkg).putString("last_played_name", name).apply() }
    fun getRomsRootUri(): String? = prefs.getString("roms_root_uri", null)
    fun setRomsRootUri(u: String?) = prefs.edit().putString("roms_root_uri", u).apply()
    fun getCustomGamesUri(): String? = prefs.getString("custom_games_uri", null)
    fun setCustomGamesUri(u: String?) = prefs.edit().putString("custom_games_uri", u).apply()
    fun getPinnedGuideUri(): String? = prefs.getString("pinned_guide_uri", null)
    fun setPinnedGuideUri(u: String?) = prefs.edit().putString("pinned_guide_uri", u).apply()
    fun getVaultDestinationUri(): String? = prefs.getString("vault_dest_uri", null)
    fun setVaultDestinationUri(u: String?) = prefs.edit().putString("vault_dest_uri", u).apply()
    fun getBacklogPool() = prefs.getString("backlog_pool", "Hades II\nChrono Trigger\nMajora's Mask 3D\nPersona 4 Golden\nMetroid Prime\nHollow Knight") ?: ""
    fun setBacklogPool(raw: String) = prefs.edit().putString("backlog_pool", raw).apply()

    fun getGameNativeNotes(): List<GameNativeNote> {
        val arr = JSONArray(prefs.getString("gn_notes", "[]") ?: "[]")
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            GameNativeNote(o.optString("id", UUID.randomUUID().toString()), o.optString("gameTitle"), o.optString("store", "Steam"),
                o.optString("protonOrWine", "Proton 11.0"), o.optString("driver", "Turnip v27"), o.optString("fpsAndSettings", "720p • 60 FPS"),
                o.optString("notes", ""), o.optLong("updatedAt", System.currentTimeMillis()))
        }
    }
    fun saveGameNativeNotes(list: List<GameNativeNote>) {
        val arr = JSONArray()
        list.forEach { n -> arr.put(JSONObject().apply { put("id", n.id); put("gameTitle", n.gameTitle); put("store", n.store); put("protonOrWine", n.protonOrWine); put("driver", n.driver); put("fpsAndSettings", n.fpsAndSettings); put("notes", n.notes); put("updatedAt", n.updatedAt) }) }
        prefs.edit().putString("gn_notes", arr.toString()).apply()
    }
    fun getMissions(): List<MissionItem> {
        val arr = JSONArray(prefs.getString("missions", "[]") ?: "[]")
        return List(arr.length()) { i -> val o = arr.getJSONObject(i); MissionItem(o.optString("id", UUID.randomUUID().toString()), o.optString("gameName"), o.optString("task"), o.optBoolean("completed", false)) }
    }
    fun saveMissions(list: List<MissionItem>) {
        val arr = JSONArray(); list.forEach { m -> arr.put(JSONObject().apply { put("id", m.id); put("gameName", m.gameName); put("task", m.task); put("completed", m.completed) }) }
        prefs.edit().putString("missions", arr.toString()).apply()
    }
    fun getVaultSourceFolders(): List<VaultFolderEntry> {
        val arr = JSONArray(prefs.getString("vault_sources", "[]") ?: "[]")
        return List(arr.length()) { i -> val o = arr.getJSONObject(i); VaultFolderEntry(o.getString("uri"), o.getString("label"), o.optString("subPath", "").ifBlank { null }) }
    }
    fun saveVaultSourceFolders(list: List<VaultFolderEntry>) {
        val arr = JSONArray(); list.forEach { f -> arr.put(JSONObject().apply { put("uri", f.uriString); put("label", f.label); put("subPath", f.subPath ?: "") }) }
        prefs.edit().putString("vault_sources", arr.toString()).apply()
    }
    fun getSessionLogs(): List<SessionLogEntry> {
        val arr = JSONArray(prefs.getString("session_logs", "[]") ?: "[]")
        return List(arr.length()) { i -> val o = arr.getJSONObject(i); SessionLogEntry(o.optString("appName"), o.optInt("durationMinutes", 1), o.optDouble("peakTempC", 34.0).toFloat(), o.optLong("timestamp", System.currentTimeMillis())) }
    }
    fun appendSessionLog(entry: SessionLogEntry) {
        val arr = JSONArray()
        (listOf(entry) + getSessionLogs()).take(20).forEach { s -> arr.put(JSONObject().apply { put("appName", s.appName); put("durationMinutes", s.durationMinutes); put("peakTempC", s.peakTempC.toDouble()); put("timestamp", s.timestamp) }) }
        prefs.edit().putString("session_logs", arr.toString()).apply()
    }
    fun exportProfileJson(): String = JSONObject().apply {
        put("gn_notes", JSONArray(prefs.getString("gn_notes", "[]") ?: "[]"))
        put("missions", JSONArray(prefs.getString("missions", "[]") ?: "[]"))
        put("backlog_pool", getBacklogPool())
    }.toString(2)
    fun importProfileJson(raw: String): Boolean = runCatching {
        val obj = JSONObject(raw)
        prefs.edit().putString("gn_notes", obj.optJSONArray("gn_notes")?.toString() ?: "[]").putString("missions", obj.optJSONArray("missions")?.toString() ?: "[]").putString("backlog_pool", obj.optString("backlog_pool", getBacklogPool())).apply(); true
    }.getOrDefault(false)
}

object ThorSystemBridge {
    fun getSecondaryDisplay(context: Context): Display? {
        val dm = context.getSystemService(DisplayManager::class.java)
        val nonDef = dm.displays.filter { it.displayId != Display.DEFAULT_DISPLAY }
        return nonDef.firstOrNull { d -> (d.mode.physicalWidth == 1240 && d.mode.physicalHeight == 1080) || (d.mode.physicalWidth == 1080 && d.mode.physicalHeight == 1240) }
            ?: nonDef.firstOrNull { it.name?.contains("Built-in", true) == true || it.displayId == 4 } ?: nonDef.firstOrNull()
    }
    fun buildBottomDeckIntent(context: Context): Pair<Intent, ActivityOptions> {
        val targetId = getSecondaryDisplay(context)?.displayId ?: Display.DEFAULT_DISPLAY
        val intent = Intent(context, BottomDeckActivity::class.java).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        return intent to ActivityOptions.makeBasic().apply { launchDisplayId = targetId }
    }
    fun launchBottomDeck(context: Context) { val (i, o) = buildBottomDeckIntent(context); runCatching { context.startActivity(i, o.toBundle()) } }
    fun launchPackageOnDisplay(context: Context, pkg: String, bottom: Boolean): Boolean {
        val i = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false; i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val id = if (bottom) getSecondaryDisplay(context)?.displayId ?: Display.DEFAULT_DISPLAY else Display.DEFAULT_DISPLAY
        context.startActivity(i, ActivityOptions.makeBasic().apply { launchDisplayId = id }.toBundle()); return true
    }
    fun isPackageInstalled(context: Context, pkg: String) = context.packageManager.getLaunchIntentForPackage(pkg) != null
    fun isScreenOn(context: Context) = context.getSystemService(PowerManager::class.java).isInteractive
    fun hasUsageAccess(context: Context) = context.getSystemService(AppOpsManager::class.java).unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
    fun openUsageAccessSettings(context: Context) { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    fun canDrawOverlays(context: Context) = Settings.canDrawOverlays(context)
    fun openOverlaySettings(context: Context) { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    fun hasDndAccess(context: Context) = context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
    fun openDndSettings(context: Context) { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    fun isDndActive(context: Context) = context.getSystemService(NotificationManager::class.java).currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
    fun setGamingDnd(context: Context, on: Boolean) {
        val nm = context.getSystemService(NotificationManager::class.java); if (!nm.isNotificationPolicyAccessGranted) return
        val t = if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL
        if (nm.currentInterruptionFilter != t) runCatching { nm.setInterruptionFilter(t) }
    }
    fun detectForegroundPackageFast(context: Context, cachedLast: String?): String? {
        if (!hasUsageAccess(context)) return null
        val usm = context.getSystemService(UsageStatsManager::class.java); val now = System.currentTimeMillis()
        val evs = usm.queryEvents(now - 15_000L, now); val ev = UsageEvents.Event(); var latest: String? = null
        while (evs.hasNextEvent()) { evs.getNextEvent(ev); if (ev.eventType == UsageEvents.Event.ACTIVITY_RESUMED && ev.packageName != context.packageName) latest = ev.packageName }
        if (latest != null) return latest
        if (cachedLast != null) return cachedLast
        return usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 6 * 3600_000L, now)?.filter { it.packageName != context.packageName && it.lastTimeUsed > 0L }?.maxByOrNull { it.lastTimeUsed }?.packageName
    }
    fun readTelemetry(context: Context): ThorTelemetry {
        val bm = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val lvl = bm?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1; val scale = bm?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (lvl >= 0 && scale > 0) (lvl * 100) / scale else 0
        val temp = (bm?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val st = bm?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val chg = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        val stat = StatFs(Environment.getDataDirectory().path)
        val mem = ActivityManager.MemoryInfo(); context.getSystemService(ActivityManager::class.java).getMemoryInfo(mem)
        val sec = getSecondaryDisplay(context); val m = sec?.mode
        return ThorTelemetry(pct, temp, chg, stat.availableBytes / 1073741824f, mem.availMem / 1073741824f, sec != null, if (m != null) "${m.physicalWidth}×${m.physicalHeight}" else "Single")
    }
    fun sendMediaKey(context: Context, keyCode: Int) {
        val am = context.getSystemService(AudioManager::class.java)
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode)); am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }
}

object WakeLockScrapeGuard {
    private var wl: PowerManager.WakeLock? = null
    fun setActive(context: Context, active: Boolean) {
        if (active) {
            if (wl?.isHeld == true) return
            wl = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AstraDeck::ScrapeGuard").apply { setReferenceCounted(false); acquire(45 * 60_000L) }
        } else { runCatching { if (wl?.isHeld == true) wl?.release() }; wl = null }
    }
    fun isHeld() = wl?.isHeld == true
}

object VaultEngine {
    private val saveKeys = setOf("saves", "save", "states", "savestates", "memcards", "savedata", "ppsspp_state", "gc", "wii")
    private val skipExts = setOf("tmp", "part", "crdownload", "nomedia")
    fun autoDiscoverSaveFolders(context: Context, parentUri: String): List<VaultFolderEntry> {
        val root = DocumentFile.fromTreeUri(context, Uri.parse(parentUri)) ?: return emptyList()
        val rn = root.name ?: "Root"; val out = mutableListOf<VaultFolderEntry>()
        root.listFiles().filter { it.isDirectory }.forEach { c ->
            val cn = c.name ?: return@forEach
            if (cn.lowercase() in saveKeys) out += VaultFolderEntry(parentUri, "$rn/$cn", cn)
            else c.listFiles().filter { it.isDirectory }.forEach { g -> val gn = g.name ?: return@forEach; if (gn.lowercase() in saveKeys) out += VaultFolderEntry(parentUri, "$cn/$gn", "$cn/$gn") }
        }
        return out.ifEmpty { listOf(VaultFolderEntry(parentUri, rn, null)) }
    }
    private fun resolveEntry(context: Context, e: VaultFolderEntry): DocumentFile? {
        var n = DocumentFile.fromTreeUri(context, Uri.parse(e.uriString)) ?: return null
        e.subPath?.takeIf { it.isNotBlank() }?.split("/")?.forEach { p -> n = n.findFile(p) ?: return null }; return n
    }
    fun hasSavesChangedSince(context: Context, sources: List<VaultFolderEntry>, sinceMs: Long) =
        sinceMs <= 0L || sources.any { val r = resolveEntry(context, it); r != null && newestMod(r, 0) > sinceMs }
    private fun newestMod(n: DocumentFile, d: Int): Long {
        if (n.isFile) return n.lastModified(); if (!n.isDirectory || d > 3) return 0L
        var max = n.lastModified(); n.listFiles().forEach { val m = newestMod(it, d + 1); if (m > max) max = m }; return max
    }
    fun createCryoSnapshot(context: Context, sources: List<VaultFolderEntry>, destUri: String, tag: String = "Manual"): Result<VaultBackupRecord> = runCatching {
        val dest = DocumentFile.fromTreeUri(context, Uri.parse(destUri)) ?: error("Destination unavailable.")
        val zipName = "AstraVault_${tag.replace(Regex("[^A-Za-z0-9_-]"), "_")}_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.zip"
        val outDoc = dest.createFile("application/zip", zipName) ?: error("Cannot create ZIP.")
        val os = context.contentResolver.openOutputStream(outDoc.uri) ?: error("Cannot open stream.")
        ZipOutputStream(BufferedOutputStream(os, 65536)).use { zos ->
            sources.forEach { src -> resolveEntry(context, src)?.takeIf { it.exists() }?.let { zipRec(context, it, src.label.replace(Regex("[^A-Za-z0-9._-]"), "_"), zos) } }
        }
        VaultBackupRecord(zipName, outDoc.uri.toString(), System.currentTimeMillis(), outDoc.length())
    }
    private fun zipRec(context: Context, n: DocumentFile, path: String, zos: ZipOutputStream) {
        if (n.isDirectory) n.listFiles().forEach { c -> c.name?.let { zipRec(context, c, "$path/$it", zos) } }
        else if (n.isFile && n.name?.substringAfterLast('.', "")?.lowercase() !in skipExts) runCatching {
            context.contentResolver.openInputStream(n.uri)?.use { inp ->
                zos.putNextEntry(ZipEntry(path)); try { BufferedInputStream(inp, 65536).copyTo(zos, 65536) } finally { runCatching { zos.closeEntry() } }
            }
        }
    }
    fun pruneOldSnapshots(context: Context, destUri: String, keep: Int = 10) {
        val list = listBackups(context, destUri).filter { it.fileName.startsWith("AstraVault_") }
        if (list.size > keep) list.drop(keep).forEach { runCatching { DocumentFile.fromSingleUri(context, Uri.parse(it.uriString))?.delete() } }
    }
    fun listBackups(context: Context, destUri: String?): List<VaultBackupRecord> {
        if (destUri.isNullOrBlank()) return emptyList()
        val r = DocumentFile.fromTreeUri(context, Uri.parse(destUri)) ?: return emptyList()
        return r.listFiles().filter { it.isFile && it.name?.endsWith(".zip", true) == true }.sortedByDescending { it.lastModified() }
            .map { VaultBackupRecord(it.name ?: "Backup.zip", it.uri.toString(), it.lastModified(), it.length()) }
    }
    fun scanTopStorageHogs(context: Context, uri: String, limit: Int = 10): List<StorageHogItem> {
        val r = DocumentFile.fromTreeUri(context, Uri.parse(uri)) ?: return emptyList()
        return r.listFiles().map { StorageHogItem(it.name ?: "?", compSize(it, 0), it.isDirectory) }.sortedByDescending { it.sizeBytes }.take(limit)
    }
    private fun compSize(d: DocumentFile, depth: Int): Long = when {
        d.isFile -> d.length(); !d.isDirectory || depth > 3 -> 0L; else -> d.listFiles().sumOf { compSize(it, depth + 1) }
    }
    fun writeSteamAppIdAndStub(context: Context, uri: String, appId: String, title: String): Result<String> = runCatching {
        val dir = DocumentFile.fromTreeUri(context, Uri.parse(uri)) ?: error("Folder unavailable.")
        val id = appId.trim(); require(id.all { it.isDigit() } && id.isNotEmpty()) { "App ID must be numeric." }
        dir.findFile("steam_appid.txt")?.delete()
        val d = dir.createFile("text/plain", "steam_appid.txt") ?: error("Failed writing steam_appid.txt")
        context.contentResolver.openOutputStream(d.uri)?.use { it.write(id.toByteArray()) }
        val stub = "${title.trim().ifEmpty { "Game_$id" }.replace(Regex("[^A-Za-z0-9 ._()-]"), "")}.steam"
        dir.findFile(stub)?.delete()
        dir.createFile("application/octet-stream", stub)?.let { s -> context.contentResolver.openOutputStream(s.uri)?.use { it.write(id.toByteArray()) } }
        "Created steam_appid.txt & $stub"
    }
    fun exportProfileToVault(context: Context, destUri: String, json: String): Result<String> = runCatching {
        val r = DocumentFile.fromTreeUri(context, Uri.parse(destUri)) ?: error("Dest unavailable.")
        r.findFile("AstraDeck_Profile.json")?.delete()
        val o = r.createFile("application/json", "AstraDeck_Profile.json") ?: error("Failed creating JSON.")
        context.contentResolver.openOutputStream(o.uri)?.use { it.write(json.toByteArray()) }; "Exported AstraDeck_Profile.json"
    }
    fun importProfileFromVault(context: Context, destUri: String): String? =
        DocumentFile.fromTreeUri(context, Uri.parse(destUri))?.findFile("AstraDeck_Profile.json")?.let { d ->
            runCatching { context.contentResolver.openInputStream(d.uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()
        }
    fun formatBytes(b: Long) = when {
        b >= 1073741824L -> String.format(Locale.US, "%.2f GB", b / 1073741824.0)
        b >= 1048576L -> String.format(Locale.US, "%.1f MB", b / 1048576.0)
        b >= 1024L -> String.format(Locale.US, "%.0f KB", b / 1024.0)
        else -> "$b B"
    }
}

object CocoonPlatformDoctor {
    private val fixes = mapOf("3ds" to "n3ds", "nintendo3ds" to "n3ds", "ds" to "nds", "nintendods" to "nds", "gamecube" to "gc", "ngc" to "gc", "wii u" to "wiiu", "ps1" to "psx", "psone" to "psx", "playstation" to "psx", "playstation2" to "ps2", "nintendo64" to "n64", "supernintendo" to "snes", "gameboyadvance" to "gba", "gameboycolor" to "gbc", "gameboy" to "gb", "genesis" to "megadrive", "dreamcast" to "dc", "pc" to "windows")
    private val mediaDirs = setOf("media", "images", "boxart", "covers", "videos")
    private val ignoreDirs = mediaDirs + setOf("bios", "saves", "states", "textures")
    private val gameExts = setOf("nsp", "xci", "iso", "chd", "rvz", "3ds", "cia", "nds", "gba", "gbc", "gb", "sfc", "smc", "nes", "z64", "n64", "pbp", "cso", "zip", "7z", "steam")

    fun auditRomsRoot(context: Context, uri: String): List<CocoonAuditFinding> {
        val root = DocumentFile.fromTreeUri(context, Uri.parse(uri)) ?: return emptyList()
        val out = mutableListOf<CocoonAuditFinding>()
        root.listFiles().filter { it.isDirectory }.forEach { dir ->
            val name = dir.name ?: return@forEach
            val exp = fixes[name.lowercase().replace("_", "").replace("-", "").trim()]
            if (exp != null && name != exp) out += CocoonAuditFinding(name, "CocoonFE may skip '$name'.", "Rename to '$exp'", exp)
            val ch = dir.listFiles()
            if (ch.isEmpty()) out += CocoonAuditFinding(name, "Empty folder.", "Add ROMs or remove")
            else if (name.lowercase() !in ignoreDirs && ch.none { it.isDirectory && it.name?.lowercase() in mediaDirs }) out += CocoonAuditFinding(name, "No media/images artwork folder.", "Run Cocoon Scraper")
            if (name.equals("steam", true) || name.equals("windows", true)) {
                if (ch.none { val n = it.name?.lowercase() ?: ""; n.endsWith(".steam") || n.endsWith(".steamappid") || n == "steam_appid.txt" }) out += CocoonAuditFinding(name, "Missing .steam stubs.", "Use Batch CustomGames")
            }
        }
        return out
    }
    fun protectMediaWithNoMedia(context: Context, uri: String): Int {
        val root = DocumentFile.fromTreeUri(context, Uri.parse(uri)) ?: return 0; var c = 0
        root.listFiles().filter { it.isDirectory }.forEach { pd ->
            pd.listFiles().filter { it.isDirectory && it.name?.lowercase() in mediaDirs }.forEach { md ->
                if (md.findFile(".nomedia") == null) { val d = runCatching { md.createFile("*/*", ".nomedia") }.getOrNull(); if (d != null) { if (d.name != ".nomedia") runCatching { d.renameTo(".nomedia") }; c++ } }
            }
        }; return c
    }
    fun runOneTapOptimizeAll(context: Context, romsUri: String): Pair<List<CocoonAuditFinding>, String> {
        val audits = auditRomsRoot(context, romsUri)
        val nomedia = protectMediaWithNoMedia(context, romsUri)
        val junk = CosmicSweepCleaner.scanJunk(context, romsUri)
        val swept = if (junk.isNotEmpty()) CosmicSweepCleaner.deleteItems(context, junk) else 0
        return audits to "✦ Optimized! Hid $nomedia art folder(s), swept $swept junk file(s), ${audits.size} folder note(s)."
    }
    fun autoRenameFolder(context: Context, rootUri: String, old: String, newName: String) =
        runCatching { DocumentFile.fromTreeUri(context, Uri.parse(rootUri))?.findFile(old)?.renameTo(newName) == true }.getOrDefault(false)
    fun batchGenerateCocoonSteamStubs(context: Context, uri: String): Int {
        val root = DocumentFile.fromTreeUri(context, Uri.parse(uri)) ?: return 0; var c = 0
        root.listFiles().filter { it.isDirectory }.forEach { gd ->
            val gn = gd.name ?: return@forEach; val af = gd.findFile("steam_appid.txt") ?: return@forEach; val sn = "$gn.steam"
            if (gd.findFile(sn) == null) {
                val id = runCatching { context.contentResolver.openInputStream(af.uri)?.bufferedReader()?.use { it.readText().trim() } }.getOrNull()
                if (!id.isNullOrBlank()) gd.createFile("application/octet-stream", sn)?.let { out -> context.contentResolver.openOutputStream(out.uri)?.use { it.write(id.toByteArray()) }; c++ }
            }
        }; return c
    }
    fun scanCustomGameFolders(context: Context, uri: String) =
        DocumentFile.fromTreeUri(context, Uri.parse(uri))?.listFiles()?.filter { it.isDirectory && it.name != null && it.name?.lowercase() !in ignoreDirs }?.mapNotNull { it.name } ?: emptyList()
    fun scanGameTitlesForRoulette(context: Context, uri: String, max: Int = 80): List<String> {
        val root = DocumentFile.fromTreeUri(context, Uri.parse(uri)) ?: return emptyList(); val titles = linkedSetOf<String>()
        root.listFiles().forEach { ch ->
            if (titles.size >= max) return@forEach; val n = ch.name ?: return@forEach
            if (ch.isDirectory && n.lowercase() !in ignoreDirs) {
                if (ch.findFile("steam_appid.txt") != null) titles += n
                else ch.listFiles().forEach { sub ->
                    if (titles.size >= max) return@forEach; val sn = sub.name ?: return@forEach
                    if (sub.isFile && sn.substringAfterLast('.', "").lowercase() in gameExts) titles += sn.substringBeforeLast('.').replace(Regex("\\s*\\([^)]*\\)"), "").trim()
                }
            } else if (ch.isFile && n.substringAfterLast('.', "").lowercase() in gameExts) titles += n.substringBeforeLast('.').replace(Regex("\\s*\\([^)]*\\)"), "").trim()
        }
        return titles.filter { it.isNotBlank() }
    }
}

object CosmicSweepCleaner {
    fun scanJunk(context: Context, uri: String, maxDepth: Int = 3): List<JunkFileFinding> {
        val r = DocumentFile.fromTreeUri(context, Uri.parse(uri)) ?: return emptyList(); val out = mutableListOf<JunkFileFinding>()
        walk(r, 0, maxDepth, out); return out
    }
    private fun walk(n: DocumentFile, d: Int, max: Int, out: MutableList<JunkFileFinding>) {
        if (d > max) return
        n.listFiles().forEach { c ->
            if (c.isDirectory) walk(c, d + 1, max, out)
            else if (c.isFile) {
                val nm = c.name ?: return@forEach; val l = nm.lowercase(); val sz = c.length()
                val rsn = when {
                    l.endsWith(".part") || l.endsWith(".tmp") || l.endsWith(".crdownload") -> "Incomplete download"
                    l == ".ds_store" || l == "thumbs.db" || l.startsWith("._") -> "OS metadata clutter"
                    sz == 0L && !l.endsWith(".steam") && !l.endsWith(".nomedia") -> "0-byte broken file"
                    else -> null
                }
                if (rsn != null) out += JunkFileFinding(nm, c.uri.toString(), sz, rsn)
            }
        }
    }
    fun deleteItems(context: Context, items: List<JunkFileFinding>) =
        items.count { runCatching { DocumentFile.fromSingleUri(context, Uri.parse(it.uriString))?.delete() == true }.getOrDefault(false) }
}
