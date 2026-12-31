package com.astradeck.thor

import android.Manifest
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import com.astradeck.thor.autopilot.AstraAutopilotService
import com.astradeck.thor.autopilot.ChargingVaultWorker
import com.astradeck.thor.core.*
import com.astradeck.thor.widget.CosmicOrbWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : ComponentActivity() {
    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        if (AstraPrefs(this).isAutopilotEnabled()) { AstraAutopilotService.start(this); ChargingVaultWorker.schedule(this) }
        setContent { AstraGalaxyTheme { AstraDeckApp(isBottomScreen = false) } }
    }
}

class BottomDeckActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        setContent {
            var focusLock by remember { mutableStateOf(true) }
            var dimLevel by remember { mutableFloatStateOf(-1f) }
            var keepAwake by remember { mutableStateOf(false) }
            LaunchedEffect(focusLock) { if (focusLock) window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) else window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) }
            LaunchedEffect(dimLevel) { window.attributes = window.attributes.apply { screenBrightness = dimLevel } }
            LaunchedEffect(keepAwake) { if (keepAwake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            AstraGalaxyTheme { AstraDeckApp(true, focusLock, { focusLock = it }, dimLevel, { dimLevel = it }, keepAwake, { keepAwake = it }) }
        }
    }
}

@Composable
fun AstraDeckApp(
    isBottomScreen: Boolean, focusLock: Boolean = false, onToggleFocus: (Boolean) -> Unit = {},
    dimLevel: Float = -1f, onDim: (Float) -> Unit = {}, keepAwake: Boolean = false, onKeepAwake: (Boolean) -> Unit = {}
) {
    val ctx = LocalContext.current; val prefs = remember { AstraPrefs(ctx) }; val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(AstraTab.PLAY) }
    var shieldOn by remember { mutableStateOf(false) }
    var celebrate by remember { mutableStateOf(false) }
    var banner by remember { mutableStateOf<String?>(null) }
    var backupTick by remember { mutableIntStateOf(0) }
    var lastTs by remember { mutableLongStateOf(prefs.getLastBackupTimestamp()) }
    var tel by remember { mutableStateOf(ThorSystemBridge.readTelemetry(ctx)) }
    var dndOn by remember { mutableStateOf(ThorSystemBridge.isDndActive(ctx)) }
    var activePkg by remember { mutableStateOf<String?>(null) }
    var manualProf by remember { mutableStateOf<AppProfile?>(null) }
    var autoShieldSec by remember { mutableIntStateOf(prefs.getAutoOledShieldSeconds()) }
    var lastTouch by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        while (true) {
            val (t, p, d) = withContext(Dispatchers.IO) { Triple(ThorSystemBridge.readTelemetry(ctx), ThorSystemBridge.detectForegroundPackage(ctx), ThorSystemBridge.isDndActive(ctx)) }
            tel = t; activePkg = p; dndOn = d
            AppRegistry.findByPackage(p)?.let { if (p != null && p !in AppRegistry.launcherPackages) prefs.setLastPlayed(p, it.displayName) }
            val ts = prefs.getLastBackupTimestamp(); if (ts > lastTs) { lastTs = ts; backupTick++ }
            delay(2500L)
        }
    }
    val prof = manualProf ?: AppRegistry.findByPackage(activePkg) ?: AppRegistry.profiles.first()
    LaunchedEffect(prof.id, isBottomScreen) { if (isBottomScreen) onDim(prefs.getDimForProfile(prof.id)) }
    LaunchedEffect(activePkg, shieldOn, autoShieldSec) {
        while (!shieldOn && autoShieldSec > 0) {
            delay(5000L); val p = AppRegistry.findByPackage(activePkg)
            if (isBottomScreen && p != null && p.id != "cocoon" && System.currentTimeMillis() - lastTouch > autoShieldSec * 1000L) shieldOn = true
        }
    }
    val mood = NovaBrain.resolveMood(tel, prof, WakeLockScrapeGuard.isHeld(), celebrate)
    val line = NovaBrain.statusLine(mood, tel, prof, prefs.getLastBackupLabel())
    if (shieldOn) { BurnInShieldOverlay(prof.displayName) { lastTouch = System.currentTimeMillis(); shieldOn = false }; return }

    val doBackup: () -> Unit = {
        val srcs = prefs.getVaultSourceFolders(); val dest = prefs.getVaultDestinationUri()
        if (srcs.isEmpty() || dest.isNullOrBlank()) { banner = "Pick Save Folders & Dest in System -> Vault first!"; tab = AstraTab.SYSTEM }
        else {
            banner = "Creating Cryo-Snapshot..."
            scope.launch {
                withContext(Dispatchers.IO) { VaultEngine.createCryoSnapshot(ctx, srcs, dest, "Quick_${prof.id}") }.onSuccess { r ->
                    withContext(Dispatchers.IO) { VaultEngine.pruneOldSnapshots(ctx, dest, 10) }
                    val st = SimpleDateFormat("MMM d HH:mm", Locale.getDefault()).format(Date(r.timestamp))
                    prefs.setLastBackupTimestamp(r.timestamp); prefs.setLastBackupLabel("$st (${VaultEngine.formatBytes(r.sizeBytes)})")
                    CosmicOrbWidgetProvider.refreshAll(ctx); lastTs = r.timestamp; backupTick++
                    banner = "✦ Saved ${r.fileName}"; celebrate = true; delay(4000L); celebrate = false; banner = null
                }.onFailure { banner = "Error: ${it.message}" }
            }
        }
    }

    GalaxyBackdrop(Modifier.pointerInput(Unit) { awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); lastTouch = System.currentTimeMillis() } } }) {
        Scaffold(containerColor = Color.Transparent, topBar = {
            Column {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column {
                        Text("✦ ASTRADECK", color = GalaxyColors.StarlightCyan, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, letterSpacing = 1.4.sp)
                        Text("${tel.batteryPercent}%${if (tel.isCharging) "⚡" else ""} • ${String.format(Locale.US, "%.1f°C", tel.batteryTempC)} • ${String.format(Locale.US, "%.1fG RAM", tel.freeRamGb)} • ${String.format(Locale.US, "%.1fG Free", tel.internalFreeGb)}",
                            color = if (tel.batteryTempC >= 41.5f) GalaxyColors.SolarAmber else GalaxyColors.AuroraGreen, fontSize = 10.sp)
                    }
                    if (isBottomScreen) FilterChip(focusLock, { onToggleFocus(!focusLock) }, { Text(if (focusLock) "Pad Locked" else "Typing Mode", fontSize = 10.sp) })
                    else if (tel.hasSecondaryDisplay) FilledTonalButton({ ThorSystemBridge.launchBottomDeck(ctx) }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)) { Text("Beam Bottom", fontSize = 11.sp) }
                }
                banner?.let { msg ->
                    Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp), RoundedCornerShape(10.dp), Color(0xCC064E3B), border = BorderStroke(1.dp, GalaxyColors.AuroraGreen)) {
                        Text(msg, color = GalaxyColors.AuroraGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                    }
                }
            }
        }, bottomBar = {
            NavigationBar(Modifier.navigationBarsPadding(), containerColor = Color(0xE6050714), tonalElevation = 0.dp) {
                AstraTab.entries.forEach { t ->
                    val ic = when (t) { AstraTab.PLAY -> Icons.Rounded.SportsEsports; AstraTab.NOVA -> Icons.Rounded.AutoAwesome; AstraTab.SYSTEM -> Icons.Rounded.Tune }
                    NavigationBarItem(tab == t, { tab = t; if (isBottomScreen) onToggleFocus(t == AstraTab.PLAY) }, { Icon(ic, t.label) }, label = { Text(t.label, fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(GalaxyColors.StarlightCyan, GalaxyColors.StarlightCyan, Color(0x337C3AED), GalaxyColors.TextMuted, GalaxyColors.TextMuted))
                }
            }
        }) { pad ->
            Box(Modifier.fillMaxSize().padding(pad).padding(horizontal = 12.dp)) {
                when (tab) {
                    AstraTab.PLAY -> PlayTab(prefs, prof, mood, line, isBottomScreen, focusLock, dndOn, { dndOn = it }, dimLevel, { l -> onDim(l); prefs.setDimForProfile(prof.id, l) },
                        keepAwake, onKeepAwake, { tab = AstraTab.NOVA; if (isBottomScreen) onToggleFocus(false) }, { tab = AstraTab.SYSTEM; if (isBottomScreen) onToggleFocus(false) },
                        { shieldOn = true }, doBackup, { onToggleFocus(!focusLock) }, { manualProf = it }, { manualProf = null })
                    AstraTab.NOVA -> NovaTab(prefs, tel, prof, mood, line, scope) { shieldOn = true }
                    AstraTab.SYSTEM -> SystemTab(prefs, tel, scope, isBottomScreen, backupTick, autoShieldSec, doBackup) { autoShieldSec = it; prefs.setAutoOledShieldSeconds(it) }
                }
            }
        }
    }
}

@Composable
private fun PlayTab(
    prefs: AstraPrefs, prof: AppProfile, mood: NovaMood, line: String, isBottom: Boolean, focusLock: Boolean, dndOn: Boolean, onDnd: (Boolean) -> Unit,
    dim: Float, onDim: (Float) -> Unit, keepAwake: Boolean, onKeepAwake: (Boolean) -> Unit, onNova: () -> Unit, onSys: () -> Unit,
    onShield: () -> Unit, onBackup: () -> Unit, onFocus: () -> Unit, onPickProf: (AppProfile) -> Unit, onAuto: () -> Unit
) {
    val ctx = LocalContext.current; var brk by remember { mutableIntStateOf(prefs.getSessionBreakMinutes()) }
    val lp = prefs.getLastPlayedPkg(); val ln = prefs.getLastPlayedName()
    val vaultReady = prefs.getVaultSourceFolders().isNotEmpty() && !prefs.getVaultDestinationUri().isNullOrBlank()
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 14.dp)) {
        item { NovaMiniDockBar(mood, line, onNova) }
        if (!vaultReady) item {
            CosmicCard(borderColor = GalaxyColors.SolarAmber) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text("Auto-Vault needs save folders once.", color = GalaxyColors.SolarAmber, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    TextButton(onSys) { Text("Setup", fontSize = 11.sp) }
                }
            }
        }
        if (lp != null && ln != null && ThorSystemBridge.isPackageInstalled(ctx, lp)) item {
            Button({ ThorSystemBridge.launchPackageOnDisplay(ctx, lp, false) }, Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4C1D95))) {
                Icon(Icons.Rounded.PlayCircle, null, tint = GalaxyColors.StarlightCyan, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                Text("Resume $ln on Top Screen", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TileBtn("OLED Shield", "Pure Black Clock", Icons.Rounded.DarkMode, GalaxyColors.StarlightCyan, Modifier.weight(1f), onShield)
                    TileBtn("Save Snapshot", "1-Tap ZIP Vault", Icons.Rounded.Save, GalaxyColors.AuroraGreen, Modifier.weight(1f), onBackup)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TileBtn(if (isBottom && focusLock) "Pad Locked" else "Focus Lock", if (focusLock) "Tap won't steal Pad" else "Keyboard unlocked", Icons.Rounded.Gamepad, GalaxyColors.PulsarViolet, Modifier.weight(1f), onFocus)
                    TileBtn(if (dndOn) "DND: Silent" else "Game DND", if (ThorSystemBridge.hasDndAccess(ctx)) "Tap to toggle" else "Enable in System", Icons.Rounded.NotificationsOff, GalaxyColors.SupernovaPink, Modifier.weight(1f)) {
                        if (ThorSystemBridge.hasDndAccess(ctx)) { val n = !dndOn; onDnd(n); ThorSystemBridge.setGamingDnd(ctx, n) } else ThorSystemBridge.openDndSettings(ctx)
                    }
                }
            }
        }
        if (isBottom) item {
            CosmicCard {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text("Per-App Dimmer", color = GalaxyColors.StarlightCyan, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { listOf(-1f to "Auto", 0.08f to "10%", 0.35f to "35%", 0.75f to "75%").forEach { (l, t) -> FilterChip(dim == l, { onDim(l) }, { Text(t, fontSize = 10.sp) }) } }
                }
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text("Break Timer", color = GalaxyColors.PulsarViolet, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { listOf(0 to "Off", 30 to "30m", 60 to "60m", 90 to "90m").forEach { (m, t) -> FilterChip(brk == m, { brk = m; prefs.setSessionBreakMinutes(m) }, { Text(t, fontSize = 10.sp) }) } }
                }
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text("Keep Bottom Screen Awake", color = GalaxyColors.TextMuted, fontSize = 11.sp); Switch(keepAwake, onKeepAwake)
                }
            }
        }
        item {
            CosmicCard {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text("In-Flight Audio", color = GalaxyColors.PulsarViolet, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilledTonalIconButton({ ThorSystemBridge.sendMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PREVIOUS) }) { Icon(Icons.Rounded.SkipPrevious, "Prev") }
                        FilledTonalIconButton({ ThorSystemBridge.sendMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) }) { Icon(Icons.Rounded.PlayArrow, "Play") }
                        FilledTonalIconButton({ ThorSystemBridge.sendMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_NEXT) }) { Icon(Icons.Rounded.SkipNext, "Next") }
                    }
                }
            }
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(false, onAuto, { Text("Auto Radar", fontSize = 11.sp) })
                AppRegistry.profiles.forEach { p -> FilterChip(p.id == prof.id, { onPickProf(p) }, { Text(p.displayName.substringBefore(" ("), fontSize = 11.sp) }) }
            }
        }
        item {
            CosmicCard(borderColor = GalaxyColors.StarlightCyan) {
                Text("${prof.displayName} • Hotkeys", color = GalaxyColors.StarlightCyan, fontWeight = FontWeight.Bold, fontSize = 14.sp); Spacer(Modifier.height(6.dp))
                prof.hotkeys.forEach { hk -> Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), Arrangement.SpaceBetween) { Text(hk.action, color = GalaxyColors.TextPrimary, fontSize = 12.sp); Text(hk.combo, color = GalaxyColors.SupernovaPink, fontWeight = FontWeight.SemiBold, fontSize = 12.sp) } }
                Spacer(Modifier.height(6.dp)); Text("✦ ${prof.proTip}", color = GalaxyColors.AuroraGreen, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun TileBtn(title: String, sub: String, icon: ImageVector, accent: Color, mod: Modifier, onClick: () -> Unit) {
    Surface(mod.clickable { onClick() }, RoundedCornerShape(14.dp), GalaxyColors.NebulaCard, border = BorderStroke(1.dp, accent.copy(alpha = 0.55f))) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = accent, modifier = Modifier.size(22.dp)); Spacer(Modifier.width(8.dp))
            Column { Text(title, color = GalaxyColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 12.sp); Text(sub, color = GalaxyColors.TextMuted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

private data class ChatMsg(val user: Boolean, val text: String)

@Composable
private fun NovaTab(prefs: AstraPrefs, tel: ThorTelemetry, prof: AppProfile, mood: NovaMood, line: String, scope: CoroutineScope, onShield: () -> Unit) {
    val ctx = LocalContext.current; var sub by remember { mutableIntStateOf(0) }
    var input by remember { mutableStateOf("") }; var chats by remember { mutableStateOf(listOf(ChatMsg(false, "Ready Commander! $line"))) }
    var gn by remember { mutableStateOf(prefs.getGameNativeNotes()) }; var mis by remember { mutableStateOf(prefs.getMissions()) }
    var gUri by remember { mutableStateOf(prefs.getPinnedGuideUri()) }; var gTxt by remember { mutableStateOf<String?>(null) }; var gBmp by remember { mutableStateOf<ImageBitmap?>(null) }
    var pcUri by remember { mutableStateOf(prefs.getCustomGamesUri()) }; var pcMsg by remember { mutableStateOf<String?>(null) }
    val sessions = remember { prefs.getSessionLogs() }
    var gnT by remember { mutableStateOf("") }; var gnP by remember { mutableStateOf("Proton 11.0-3") }; var gnD by remember { mutableStateOf("Turnip v27") }; var gnF by remember { mutableStateOf("720p • 60 FPS") }; var gnM by remember { mutableStateOf("") }
    var mG by remember { mutableStateOf("") }; var mT by remember { mutableStateOf("") }; var pool by remember { mutableStateOf(prefs.getBacklogPool()) }; var pick by remember { mutableStateOf<String?>(null) }

    val syncPc: (String) -> Unit = { u ->
        scope.launch {
            val dirs = withContext(Dispatchers.IO) { CocoonPlatformDoctor.scanCustomGameFolders(ctx, u) }
            val ex = gn.map { it.gameTitle.lowercase() }.toSet()
            val add = dirs.filter { it.lowercase() !in ex }.map { GameNativeNote(UUID.randomUUID().toString(), it, "PC", gnP, gnD, gnF, "Auto-imported", System.currentTimeMillis()) }
            if (add.isNotEmpty()) { gn = add + gn; prefs.saveGameNativeNotes(gn); pcMsg = "✦ Imported ${add.size} PC game(s)!" } else pcMsg = "All ${dirs.size} folder(s) already logged."
        }
    }
    val guideP = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) { runCatching { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }; gUri = u.toString(); prefs.setPinnedGuideUri(gUri) } }
    val scanP = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> if (u != null) scope.launch { val s = withContext(Dispatchers.IO) { CocoonPlatformDoctor.scanGameTitlesForRoulette(ctx, u.toString()) }; if (s.isNotEmpty()) { pool = s.joinToString("\n"); prefs.setBacklogPool(pool); pick = "Loaded ${s.size} games!" } } }
    val pcP = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> if (u != null) { runCatching { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }; pcUri = u.toString(); prefs.setCustomGamesUri(pcUri); syncPc(u.toString()) } }

    LaunchedEffect(gUri) {
        gTxt = null; gBmp = null
        gUri?.let { s -> withContext(Dispatchers.IO) { val p = Uri.parse(s); val m = ctx.contentResolver.getType(p) ?: ""; if (m.startsWith("image/")) gBmp = runCatching { ctx.contentResolver.openInputStream(p)?.use { BitmapFactory.decodeStream(it)?.asImageBitmap() } }.getOrNull() else gTxt = runCatching { ctx.contentResolver.openInputStream(p)?.bufferedReader()?.use { it.readText().take(12000) } }.getOrNull() } }
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 14.dp)) {
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { FilterChip(sub == 0, { sub = 0 }, { Text("Co-Pilot") }); FilterChip(sub == 1, { sub = 1 }, { Text("PC & Guides") }); FilterChip(sub == 2, { sub = 2 }, { Text("Checklists") }) } }
        when (sub) {
            0 -> {
                item {
                    CosmicCard(borderColor = GalaxyColors.StarlightCyan) {
                        Row(verticalAlignment = Alignment.CenterVertically) { NovaAvatarCanvas(mood, 82.dp); Spacer(Modifier.width(10.dp)); Column(Modifier.weight(1f)) { Text("NOVA • OFFLINE CO-PILOT", color = GalaxyColors.SupernovaPink, fontSize = 10.sp, fontWeight = FontWeight.Bold); Text(line, color = GalaxyColors.TextPrimary, fontSize = 12.sp) } }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onShield, Modifier.weight(1f)) { Text("OLED Shield", fontSize = 11.sp) }
                            Button({ val l = pool.lines().map { it.trim() }.filter { it.isNotEmpty() }; pick = if (l.isNotEmpty()) l.random() else "Add games below" }, Modifier.weight(1f)) { Text("Pick Game", fontSize = 11.sp) }
                        }
                        pick?.let { Spacer(Modifier.height(6.dp)); Text("✦ $it", color = GalaxyColors.AuroraGreen, fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                    }
                }
                if (sessions.isNotEmpty()) item {
                    CosmicCard {
                        Text("Playtime Stats", color = GalaxyColors.AuroraGreen, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Text("Total: ${sessions.sumOf { it.durationMinutes }}m • Top: ${sessions.groupBy { it.appName }.maxByOrNull { it.value.sumOf { s -> s.durationMinutes } }?.key ?: "-"} • Peak: ${String.format(Locale.US, "%.1f°C", sessions.maxOf { it.peakTempC })}", color = GalaxyColors.TextMuted, fontSize = 11.sp)
                    }
                }
                item { Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf("What should I play?", "Cocoon tips", "GameNative setup", "Hotkeys", "RAM & temp", "Backup status").forEach { q -> SuggestionChip({ chats = chats + ChatMsg(true, q) + ChatMsg(false, NovaBrain.answer(q, tel, prof, prefs)) }, { Text(q, fontSize = 11.sp) }) } } }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(input, { input = it }, placeholder = { Text("Ask Nova...") }, singleLine = true, modifier = Modifier.weight(1f))
                        FilledIconButton({ if (input.isNotBlank()) { val q = input.trim(); chats = chats + ChatMsg(true, q) + ChatMsg(false, NovaBrain.answer(q, tel, prof, prefs)); input = "" } }) { Icon(Icons.Rounded.Send, "Ask") }
                    }
                }
                items(chats.reversed()) { m -> CosmicCard(borderColor = if (m.user) GalaxyColors.PulsarViolet else GalaxyColors.StarlightCyan) { Text(if (m.user) "YOU" else "✦ NOVA", color = if (m.user) GalaxyColors.PulsarViolet else GalaxyColors.StarlightCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold); Text(m.text, color = GalaxyColors.TextPrimary, fontSize = 12.sp) } }
                item { CosmicCard { Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) { Text("Game Roulette Pool", color = GalaxyColors.PulsarViolet, fontWeight = FontWeight.Bold, fontSize = 12.sp); TextButton({ scanP.launch(null) }) { Text("Auto-Scan ROMs", fontSize = 11.sp) } }; OutlinedTextField(pool, { pool = it; prefs.setBacklogPool(it) }, Modifier.fillMaxWidth()) } }
            }
            1 -> {
                item {
                    CosmicCard {
                        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                            Text("GameNative Notebook", color = GalaxyColors.StarlightCyan, fontWeight = FontWeight.Bold)
                            TextButton({ val s = pcUri; if (s != null) syncPc(s) else pcP.launch(null) }) { Text(if (pcUri == null) "Auto-Import PC" else "Sync PC Folder", fontSize = 11.sp) }
                        }
                        pcMsg?.let { Text(it, color = GalaxyColors.AuroraGreen, fontSize = 11.sp) }
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AssistChip({ gnP = "Proton 11.0-3"; gnD = "Turnip v27"; gnF = "720p • 60 FPS" }, { Text("SD8Gen2 60fps", fontSize = 10.sp) })
                            AssistChip({ gnP = "Proton 10.0"; gnD = "Turnip v26"; gnF = "540p • 30 FPS"; gnM = "Eco TDP" }, { Text("Battery Saver", fontSize = 10.sp) })
                        }
                        OutlinedTextField(gnT, { gnT = it }, label = { Text("PC Game Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { OutlinedTextField(gnP, { gnP = it }, label = { Text("Proton") }, singleLine = true, modifier = Modifier.weight(1f)); OutlinedTextField(gnD, { gnD = it }, label = { Text("Driver") }, singleLine = true, modifier = Modifier.weight(1f)) }
                        OutlinedTextField(gnF, { gnF = it }, label = { Text("Res / FPS") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(gnM, { gnM = it }, label = { Text("Notes / DXVK") }, modifier = Modifier.fillMaxWidth()); Spacer(Modifier.height(6.dp))
                        Button({ if (gnT.isNotBlank()) { gn = listOf(GameNativeNote(UUID.randomUUID().toString(), gnT.trim(), "PC", gnP, gnD, gnF, gnM, System.currentTimeMillis())) + gn; prefs.saveGameNativeNotes(gn); gnT = ""; gnM = "" } }, Modifier.fillMaxWidth()) { Text("Save PC Profile") }
                    }
                }
                items(gn, key = { it.id }) { n ->
                    CosmicCard(borderColor = GalaxyColors.PulsarViolet) {
                        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Text(n.gameTitle, color = GalaxyColors.TextPrimary, fontWeight = FontWeight.Bold); Text("Remove", color = GalaxyColors.SupernovaPink, fontSize = 11.sp, modifier = Modifier.clickable { gn = gn.filterNot { it.id == n.id }; prefs.saveGameNativeNotes(gn) }) }
                        Text("${n.protonOrWine} • ${n.driver} • ${n.fpsAndSettings}", color = GalaxyColors.StarlightCyan, fontSize = 11.sp)
                        if (n.notes.isNotBlank()) Text(n.notes, color = GalaxyColors.TextMuted, fontSize = 11.sp)
                    }
                }
                item {
                    CosmicCard {
                        Text("Pinned Guide (.txt / .md / Image)", color = GalaxyColors.StarlightCyan, fontWeight = FontWeight.Bold); Spacer(Modifier.height(4.dp))
                        Button({ guideP.launch(arrayOf("text/plain", "text/markdown", "image/*")) }) { Text("Pick Guide or Map Image") }
                        gBmp?.let { b -> Spacer(Modifier.height(8.dp)); Image(b, "Map", Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.FillWidth) }
                        gTxt?.let { Spacer(Modifier.height(6.dp)); Text(it, color = GalaxyColors.TextPrimary, fontSize = 12.sp) }
                    }
                }
            }
            else -> {
                item {
                    CosmicCard {
                        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                            Text("Mission Checklist", color = GalaxyColors.StarlightCyan, fontWeight = FontWeight.Bold)
                            Row { TextButton({ mG = prof.displayName.substringBefore(" (") }) { Text("Active", fontSize = 11.sp) }; if (mis.any { it.completed }) TextButton({ mis = mis.filterNot { it.completed }; prefs.saveMissions(mis) }) { Text("Clear Done", fontSize = 11.sp) } }
                        }
                        OutlinedTextField(mG, { mG = it }, label = { Text("Game") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(mT, { mT = it }, label = { Text("Objective / Item") }, singleLine = true, modifier = Modifier.fillMaxWidth()); Spacer(Modifier.height(6.dp))
                        Button({ if (mT.isNotBlank()) { mis = listOf(MissionItem(UUID.randomUUID().toString(), mG.ifBlank { "General" }, mT.trim(), false)) + mis; prefs.saveMissions(mis); mT = "" } }, Modifier.fillMaxWidth()) { Text("Add Objective") }
                    }
                }
                items(mis, key = { it.id }) { m ->
                    CosmicCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(m.completed, { c -> mis = mis.map { if (it.id == m.id) it.copy(completed = c) else it }; prefs.saveMissions(mis) })
                            Column(Modifier.weight(1f)) { Text(m.task, color = if (m.completed) GalaxyColors.TextMuted else GalaxyColors.TextPrimary, fontSize = 12.sp); Text(m.gameName, color = GalaxyColors.PulsarViolet, fontSize = 10.sp) }
                            IconButton({ mis = mis.filterNot { it.id == m.id }; prefs.saveMissions(mis) }) { Icon(Icons.Rounded.DeleteOutline, "Del", tint = GalaxyColors.SupernovaPink) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SystemTab(prefs: AstraPrefs, tel: ThorTelemetry, scope: CoroutineScope, isBottom: Boolean, tick: Int, shieldSec: Int, onBackup: () -> Unit, onShieldSec: (Int) -> Unit) {
    val ctx = LocalContext.current
    var autoOn by remember { mutableStateOf(prefs.isAutopilotEnabled()) }; var beamOn by remember { mutableStateOf(prefs.isAutoBeamEnabled()) }
    var exitBk by remember { mutableStateOf(prefs.isAutoBackupOnExitEnabled()) }; var dndOn by remember { mutableStateOf(prefs.isAutoDndEnabled()) }
    var wakeOn by remember { mutableStateOf(prefs.isScrapeGuardAutoEnabled()) }; var sweepOn by remember { mutableStateOf(prefs.isNightlySweepEnabled()) }
    var chgPct by remember { mutableIntStateOf(prefs.getChargeAlertPercent()) }
    var srcs by remember { mutableStateOf(prefs.getVaultSourceFolders()) }; var dest by remember { mutableStateOf(prefs.getVaultDestinationUri()) }
    var bks by remember { mutableStateOf<List<VaultBackupRecord>>(emptyList()) }; var hogs by remember { mutableStateOf<List<StorageHogItem>>(emptyList()) }
    var junk by remember { mutableStateOf<List<JunkFileFinding>>(emptyList()) }; var vMsg by remember { mutableStateOf("Ready") }
    var romsUri by remember { mutableStateOf(prefs.getRomsRootUri()) }; var pcUri by remember { mutableStateOf(prefs.getCustomGamesUri()) }
    var audits by remember { mutableStateOf<List<CocoonAuditFinding>>(emptyList()) }; var aMsg by remember { mutableStateOf(if (romsUri != null) "Saved ROMs root ready." else "Audit ROMs for CocoonFE.") }
    var sId by remember { mutableStateOf("") }; var sTitle by remember { mutableStateOf("") }; var stMsg by remember { mutableStateOf<String?>(null) }
    var kLog by remember { mutableStateOf("Press any Thor button here to test") }; var px by remember { mutableIntStateOf(-1) }

    LaunchedEffect(dest, tick) { bks = withContext(Dispatchers.IO) { VaultEngine.listBackups(ctx, dest) } }
    val srcP = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> if (u != null) { runCatching { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }; srcs = (srcs + VaultFolderEntry(u.toString(), DocumentFile.fromTreeUri(ctx, u)?.name ?: "Saves")).distinctBy { it.uriString to it.subPath }; prefs.saveVaultSourceFolders(srcs) } }
    val findP = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> if (u != null) { runCatching { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }; scope.launch { val f = withContext(Dispatchers.IO) { VaultEngine.autoDiscoverSaveFolders(ctx, u.toString()) }; srcs = (srcs + f).distinctBy { it.uriString to it.subPath }; prefs.saveVaultSourceFolders(srcs); vMsg = "✦ Auto-added ${f.size} folder(s)!" } } }
    val destP = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> if (u != null) { runCatching { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }; dest = u.toString(); prefs.setVaultDestinationUri(dest) } }
    val hogP = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> if (u != null) scope.launch { hogs = withContext(Dispatchers.IO) { VaultEngine.scanTopStorageHogs(ctx, u.toString()) }; vMsg = "Found ${hogs.size} items" } }
    val jnkP = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> if (u != null) scope.launch { junk = withContext(Dispatchers.IO) { CosmicSweepCleaner.scanJunk(ctx, u.toString()) }; vMsg = if (junk.isEmpty()) "✦ Zero junk!" else "Found ${junk.size} junk item(s)" } }
    val romP = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> if (u != null) { runCatching { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }; romsUri = u.toString(); prefs.setRomsRootUri(romsUri); scope.launch { audits = withContext(Dispatchers.IO) { CocoonPlatformDoctor.auditRomsRoot(ctx, u.toString()) }; aMsg = if (audits.isEmpty()) "✦ CocoonFE-ready!" else "Found ${audits.size} note(s)." } } }
    val batP = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> if (u != null) { runCatching { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }; pcUri = u.toString(); prefs.setCustomGamesUri(pcUri); scope.launch { stMsg = "✦ Created ${withContext(Dispatchers.IO) { CocoonPlatformDoctor.batchGenerateCocoonSteamStubs(ctx, u.toString()) }} .steam file(s)!" } } }
    val sngP = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> if (u != null) scope.launch { stMsg = withContext(Dispatchers.IO) { VaultEngine.writeSteamAppIdAndStub(ctx, u.toString(), sId, sTitle) }.fold({ "✦ $it" }, { "Error: ${it.message}" }) } }

    if (px >= 0) {
        val c = listOf(Color.Red, Color.Green, Color.Blue, Color.White, Color.Black)
        Box(Modifier.fillMaxSize().background(c[px]).clickable { px = if (px + 1 >= c.size) -1 else px + 1 }, contentAlignment = Alignment.BottomCenter) { Text("Tap to cycle OLED check (${px + 1}/5)", color = Color.Gray, fontSize = 11.sp, modifier = Modifier.padding(16.dp)) }; return
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 14.dp)) {
        item {
            CosmicCard(borderColor = GalaxyColors.AuroraGreen) {
                Text("1. Guided Setup & Autopilot (100% Free)", color = GalaxyColors.AuroraGreen, fontWeight = FontWeight.Bold); Spacer(Modifier.height(6.dp))
                PermRow("Usage Radar (Detect Games)", ThorSystemBridge.hasUsageAccess(ctx)) { ThorSystemBridge.openUsageAccessSettings(ctx) }
                PermRow("Overlay Auto-Beam (Bottom OLED)", ThorSystemBridge.canDrawOverlays(ctx)) { ThorSystemBridge.openOverlaySettings(ctx) }
                PermRow("Gaming DND Policy", ThorSystemBridge.hasDndAccess(ctx)) { ThorSystemBridge.openDndSettings(ctx) }
                HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Color(0x22FFFFFF))
                ToggleRow("Background Autopilot Daemon", autoOn) { autoOn = it; prefs.setAutopilotEnabled(it); if (it) AstraAutopilotService.start(ctx) else AstraAutopilotService.stop(ctx) }
                ToggleRow("Auto-Beam to Bottom OLED", beamOn) { beamOn = it; prefs.setAutoBeamEnabled(it) }
                ToggleRow("Auto-Backup Saves (Exit & Pre-Update)", exitBk) { exitBk = it; prefs.setAutoBackupOnExitEnabled(it) }
                ToggleRow("Auto-DND While Gaming", dndOn) { dndOn = it; prefs.setAutoDndEnabled(it) }
                ToggleRow("Scrape Wake-Guard (Cocoon/PC)", wakeOn) { wakeOn = it; prefs.setScrapeGuardAutoEnabled(it) }
                ToggleRow("Overnight Charging Junk Sweep", sweepOn) { sweepOn = it; prefs.setNightlySweepEnabled(it) }
                Text("Auto-OLED Shield Timer:", color = GalaxyColors.TextMuted, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf(0 to "Off", 60 to "60s", 90 to "90s", 180 to "3m").forEach { (s, l) -> FilterChip(shieldSec == s, { onShieldSec(s) }, { Text(l, fontSize = 11.sp) }) } }
                Text("Charge Alert Limit:", color = GalaxyColors.TextMuted, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf(0 to "Off", 80 to "80%", 85 to "85%", 90 to "90%").forEach { (p, l) -> FilterChip(chgPct == p, { chgPct = p; prefs.setChargeAlertPercent(p) }, { Text(l, fontSize = 11.sp) }) } }
            }
        }
        item {
            CosmicCard(borderColor = GalaxyColors.StarlightCyan) {
                Text("2. Installed Quick-Launch (${tel.secondaryResolution})", color = GalaxyColors.StarlightCyan, fontWeight = FontWeight.Bold)
                AppRegistry.profiles.forEach { p ->
                    val pkg = p.packageNames.firstOrNull { ThorSystemBridge.isPackageInstalled(ctx, it) }
                    if (pkg != null) Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(p.displayName, color = GalaxyColors.TextPrimary, fontSize = 11.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        OutlinedButton({ ThorSystemBridge.launchPackageOnDisplay(ctx, pkg, false) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("Top", fontSize = 10.sp) }; Spacer(Modifier.width(3.dp))
                        OutlinedButton({ ThorSystemBridge.launchPackageOnDisplay(ctx, pkg, true) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("Bot", fontSize = 10.sp) }; Spacer(Modifier.width(3.dp))
                        FilledTonalButton({ ThorSystemBridge.launchPackageOnDisplay(ctx, pkg, false); if (!isBottom) ThorSystemBridge.launchBottomDeck(ctx) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("Dual", fontSize = 10.sp) }
                    }
                }
                val tools = AppRegistry.ecosystemTools.filter { ThorSystemBridge.isPackageInstalled(ctx, it.second) }
                if (tools.isNotEmpty()) {
                    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Color(0x22FFFFFF))
                    Text("Thor Companion Tools:", color = GalaxyColors.PulsarViolet, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    tools.forEach { (n, pk) -> Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) { Text("✦ $n", color = GalaxyColors.TextMuted, fontSize = 11.sp); TextButton({ ThorSystemBridge.launchPackageOnDisplay(ctx, pk, false) }) { Text("Open", fontSize = 10.sp) } } }
                }
            }
        }
        item {
            CosmicCard(borderColor = GalaxyColors.PulsarViolet) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) { Text("3. Save Vault & Storage", color = GalaxyColors.PulsarViolet, fontWeight = FontWeight.Bold); TextButton({ scope.launch { bks = withContext(Dispatchers.IO) { VaultEngine.listBackups(ctx, dest) } } }) { Text("Refresh", fontSize = 11.sp) } }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { OutlinedButton({ srcP.launch(null) }, Modifier.weight(1f)) { Text("+ Save Folder", fontSize = 11.sp) }; OutlinedButton({ findP.launch(null) }, Modifier.weight(1f)) { Text("Auto-Find Saves", fontSize = 11.sp) } }
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { OutlinedButton({ destP.launch(null) }, Modifier.weight(1f)) { Text(if (dest == null) "Pick Vault Dest" else "Dest ✓", fontSize = 11.sp) }; Button(onBackup, Modifier.weight(1f)) { Text("Backup Now", fontSize = 11.sp) } }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(enabled = dest != null, onClick = { scope.launch { vMsg = withContext(Dispatchers.IO) { VaultEngine.exportProfileToVault(ctx, dest!!, prefs.exportProfileJson()) }.fold({ "✦ $it" }, { "Err: ${it.message}" }) } }, modifier = Modifier.weight(1f)) { Text("Export JSON", fontSize = 10.sp) }
                    OutlinedButton(enabled = dest != null, onClick = { scope.launch { val r = withContext(Dispatchers.IO) { VaultEngine.importProfileFromVault(ctx, dest!!) }; vMsg = if (r != null && prefs.importProfileJson(r)) "✦ Restored JSON!" else "No Profile JSON found" } }, modifier = Modifier.weight(1f)) { Text("Import JSON", fontSize = 10.sp) }
                }
                srcs.forEach { s -> Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Text("• ${s.label}", color = GalaxyColors.TextPrimary, fontSize = 11.sp); Text("Remove", color = GalaxyColors.SupernovaPink, fontSize = 11.sp, modifier = Modifier.clickable { srcs = srcs.filterNot { it.uriString == s.uriString && it.subPath == s.subPath }; prefs.saveVaultSourceFolders(srcs) }) } }
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { OutlinedButton({ hogP.launch(null) }, Modifier.weight(1f)) { Text("Storage Hogs", fontSize = 11.sp) }; OutlinedButton({ jnkP.launch(null) }, Modifier.weight(1f)) { Text("Sweep Junk", fontSize = 11.sp) } }
                if (junk.isNotEmpty()) Button({ scope.launch { val n = withContext(Dispatchers.IO) { CosmicSweepCleaner.deleteItems(ctx, junk) }; junk = emptyList(); vMsg = "✦ Cleaned $n junk file(s)!" } }, Modifier.fillMaxWidth()) { Text("Delete ${junk.size} Junk File(s)") }
                hogs.forEach { h -> Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Text("${if (h.isDirectory) "📁" else "📄"} ${h.name}", color = GalaxyColors.TextPrimary, fontSize = 11.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis); Text(VaultEngine.formatBytes(h.sizeBytes), color = GalaxyColors.SolarAmber, fontSize = 11.sp) } }
                bks.take(5).forEach { b -> Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Text("✦ ${b.fileName}", color = GalaxyColors.TextMuted, fontSize = 10.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis); Text(VaultEngine.formatBytes(b.sizeBytes), color = GalaxyColors.AuroraGreen, fontSize = 10.sp) } }
                Text(vMsg, color = GalaxyColors.AuroraGreen, fontSize = 11.sp)
            }
        }
        item {
            CosmicCard(borderColor = GalaxyColors.SupernovaPink) {
                Text("4. CocoonFE Doctor & Thor Lab", color = GalaxyColors.SupernovaPink, fontWeight = FontWeight.Bold); Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button({ romP.launch(null) }, Modifier.weight(1f)) { Text(if (romsUri == null) "Pick ROMs Root" else "Change ROMs", fontSize = 11.sp) }
                    if (romsUri != null) OutlinedButton({ scope.launch { audits = withContext(Dispatchers.IO) { CocoonPlatformDoctor.auditRomsRoot(ctx, romsUri!!) }; aMsg = if (audits.isEmpty()) "✦ CocoonFE-ready!" else "Found ${audits.size} note(s)." } }, Modifier.weight(1f)) { Text("Re-Audit", fontSize = 11.sp) }
                }
                if (romsUri != null) {
                    Spacer(Modifier.height(4.dp))
                    OutlinedButton({ scope.launch { aMsg = "✦ Protected ${withContext(Dispatchers.IO) { CocoonPlatformDoctor.protectMediaWithNoMedia(ctx, romsUri!!) }} media folder(s)!" } }, Modifier.fillMaxWidth()) { Text("Hide Cocoon Art from Gallery (.nomedia)", fontSize = 11.sp) }
                }
                Text(aMsg, color = GalaxyColors.AuroraGreen, fontSize = 11.sp)
                audits.forEach { f ->
                    val tgt = f.canAutoRenameTo; val rUri = romsUri
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text("• ${f.folderName}: ${f.issue}", color = GalaxyColors.SolarAmber, fontSize = 11.sp); Text("  ${f.suggestedFix}", color = GalaxyColors.TextMuted, fontSize = 10.sp) }
                        if (tgt != null && rUri != null) TextButton({ scope.launch { if (withContext(Dispatchers.IO) { CocoonPlatformDoctor.autoRenameFolder(ctx, rUri, f.folderName, tgt) }) { audits = withContext(Dispatchers.IO) { CocoonPlatformDoctor.auditRomsRoot(ctx, rUri) }; aMsg = "✦ Renamed -> $tgt" } else aMsg = "Rename failed" } }) { Text("Auto-Fix", fontSize = 11.sp) }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Color(0x22FFFFFF))
                OutlinedTextField(sId, { sId = it }, label = { Text("Steam App ID (e.g. 1145360)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(sTitle, { sTitle = it }, label = { Text("Game Title") }, singleLine = true, modifier = Modifier.fillMaxWidth()); Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(enabled = sId.isNotBlank(), onClick = { sngP.launch(null) }, modifier = Modifier.weight(1f)) { Text("Write 1 Stub", fontSize = 11.sp) }
                    Button({ val sv = pcUri; if (sv != null) scope.launch { stMsg = "✦ Synced ${withContext(Dispatchers.IO) { CocoonPlatformDoctor.batchGenerateCocoonSteamStubs(ctx, sv) }} .steam file(s)!" } else batP.launch(null) }, Modifier.weight(1f)) { Text(if (pcUri == null) "Batch CustomGames" else "Sync CustomGames", fontSize = 11.sp) }
                }
                stMsg?.let { Text(it, color = GalaxyColors.AuroraGreen, fontSize = 11.sp) }
                HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Color(0x22FFFFFF))
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).border(1.dp, GalaxyColors.NebulaBorder, RoundedCornerShape(10.dp)).background(Color(0x66000000)).focusable().onKeyEvent { e ->
                    if (e.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) kLog = "Key: ${e.nativeKeyEvent.keyCode} (${KeyEvent.keyCodeToString(e.nativeKeyEvent.keyCode)})"; false
                }.padding(10.dp)) { Text(kLog, color = GalaxyColors.AuroraGreen, fontSize = 11.sp) }
                Spacer(Modifier.height(6.dp)); OutlinedButton({ px = 0 }, Modifier.fillMaxWidth()) { Text("5-Color OLED Pixel & Uniformity Sweep") }
            }
        }
    }
}

@Composable
private fun PermRow(lbl: String, ok: Boolean, onGo: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(lbl, color = GalaxyColors.TextPrimary, fontSize = 12.sp)
        if (ok) Text("✓ Ready", color = GalaxyColors.AuroraGreen, fontWeight = FontWeight.Bold, fontSize = 11.sp) else TextButton(onGo, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Enable", fontSize = 11.sp) }
    }
}

@Composable
private fun ToggleRow(lbl: String, v: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) { Text(lbl, color = GalaxyColors.TextPrimary, fontSize = 12.sp); Switch(v, onChange) }
}
