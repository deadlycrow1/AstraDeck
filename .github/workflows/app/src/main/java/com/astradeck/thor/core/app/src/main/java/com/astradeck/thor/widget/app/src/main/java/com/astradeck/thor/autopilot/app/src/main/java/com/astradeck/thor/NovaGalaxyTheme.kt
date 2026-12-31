package com.astradeck.thor

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.astradeck.thor.core.*
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

object GalaxyColors {
    val DeepVoid = Color(0xFF03040B)
    val NebulaCard = Color(0xCC0C1024)
    val NebulaBorder = Color(0x557C3AED)
    val StarlightCyan = Color(0xFF38BDF8)
    val PulsarViolet = Color(0xFFA78BFA)
    val SupernovaPink = Color(0xFFF472B6)
    val AuroraGreen = Color(0xFF34D399)
    val SolarAmber = Color(0xFFFBBF24)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextMuted = Color(0xFF94A3B8)
}

@Composable
fun AstraGalaxyTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = GalaxyColors.StarlightCyan, secondary = GalaxyColors.PulsarViolet, tertiary = GalaxyColors.SupernovaPink,
            background = GalaxyColors.DeepVoid, surface = GalaxyColors.NebulaCard, onBackground = GalaxyColors.TextPrimary, onSurface = GalaxyColors.TextPrimary
        ), content = content
    )
}

private data class Star(val x: Float, val y: Float, val size: Float, val phase: Float, val speed: Float, val tint: Color)

@Composable
fun GalaxyBackdrop(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val stars = remember {
        val rng = Random(42); val p = listOf(Color.White, GalaxyColors.StarlightCyan, GalaxyColors.PulsarViolet, GalaxyColors.SupernovaPink)
        List(65) { Star(rng.nextFloat(), rng.nextFloat(), 1.2f + rng.nextFloat() * 2.5f, rng.nextFloat() * 6.28f, 0.008f + rng.nextFloat() * 0.02f, p[rng.nextInt(4)]) }
    }
    val inf = rememberInfiniteTransition(label = "cosmos")
    val drift by inf.animateFloat(0f, 1f, infiniteRepeatable(tween(24000, easing = LinearEasing)), label = "d")
    val twinkle by inf.animateFloat(0f, 6.283f, infiniteRepeatable(tween(4500, easing = LinearEasing)), label = "t")
    Box(modifier.fillMaxSize().background(GalaxyColors.DeepVoid)) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Brush.radialGradient(listOf(Color(0x286D28D9), Color.Transparent), Offset(size.width * 0.2f, size.height * 0.18f), size.maxDimension * 0.55f), size.maxDimension * 0.55f, Offset(size.width * 0.2f, size.height * 0.18f))
            drawCircle(Brush.radialGradient(listOf(Color(0x220EA5E9), Color.Transparent), Offset(size.width * 0.85f, size.height * 0.78f), size.maxDimension * 0.5f), size.maxDimension * 0.5f, Offset(size.width * 0.85f, size.height * 0.78f))
            stars.forEach { s ->
                val yPos = ((s.y + drift * s.speed * 12f) % 1f) * size.height
                drawCircle(s.tint.copy(alpha = 0.25f + 0.65f * ((sin(twinkle + s.phase) + 1f) / 2f)), s.size, Offset(s.x * size.width, yPos))
            }
        }
        content()
    }
}

@Composable
fun CosmicCard(modifier: Modifier = Modifier, borderColor: Color = GalaxyColors.NebulaBorder, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), RoundedCornerShape(16.dp), GalaxyColors.NebulaCard, border = BorderStroke(1.dp, borderColor)) {
        Column(Modifier.padding(14.dp), content = content)
    }
}

@Composable
fun BurnInShieldOverlay(activeGame: String, onWake: () -> Unit) {
    var idx by remember { mutableIntStateOf(0) }; var timeTxt by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { val fmt = SimpleDateFormat("HH:mm", Locale.getDefault()); while (true) { timeTxt = fmt.format(Date()); idx = (idx + 1) % 5; delay(45_000L) } }
    val aligns = listOf(Alignment.Center, Alignment.TopCenter, Alignment.BottomCenter, Alignment.CenterStart, Alignment.CenterEnd)
    Box(Modifier.fillMaxSize().background(Color.Black).clickable { onWake() }.padding(32.dp), contentAlignment = aligns[idx]) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(timeTxt, color = Color(0xFF475569), fontSize = 36.sp, fontWeight = FontWeight.Light)
            Text("✦ OLED SHIELD • $activeGame", color = Color(0xFF334155), fontSize = 11.sp)
            Text("Tap anywhere to wake AstraDeck", color = Color(0xFF1E293B), fontSize = 10.sp)
        }
    }
}

object NovaBrain {
    fun resolveMood(t: ThorTelemetry, prof: AppProfile, scrape: Boolean, celebrate: Boolean) = when {
        celebrate -> NovaMood.VAULT_CELEBRATE; t.batteryTempC >= 41.5f -> NovaMood.THERMAL_ALERT
        scrape -> NovaMood.SCRAPE_GUARD; prof.id != "cocoon" -> NovaMood.HYPER_GAMING; else -> NovaMood.SERENE
    }
    fun statusLine(m: NovaMood, t: ThorTelemetry, prof: AppProfile, lastBackup: String) = when (m) {
        NovaMood.THERMAL_ALERT -> "Temp ${String.format(Locale.US, "%.1f°C", t.batteryTempC)}! Check Smart Fan or enable OLED Shield."
        NovaMood.SCRAPE_GUARD -> "Wake-Guard active—keeping Thor awake for Cocoon / PC downloads."
        NovaMood.HYPER_GAMING -> "Locked on ${prof.displayName} • RAM ${String.format(Locale.US, "%.1f GB", t.freeRamGb)} • Vault: $lastBackup"
        NovaMood.VAULT_CELEBRATE -> "Cryo-Snapshot secured in orbit!"
        NovaMood.SERENE -> "${t.batteryPercent}% • ${String.format(Locale.US, "%.1f GB", t.freeRamGb)} RAM • ${String.format(Locale.US, "%.1f GB", t.internalFreeGb)} Free"
    }
    fun answer(query: String, t: ThorTelemetry, prof: AppProfile, prefs: AstraPrefs): String {
        val q = query.lowercase(); val pool = prefs.getBacklogPool().lines().map { it.trim() }.filter { it.isNotEmpty() }
        return when {
            "play" in q || "pick" in q -> "✦ Cosmic Roulette picks **${if (pool.isNotEmpty()) pool.random() else "Chrono Trigger"}**! (${prefs.getMissions().count { !it.completed }} tasks open.)"
            "cocoon" in q || "folder" in q -> "✦ Run Cocoon Platform Doctor in System to fix folder names & hide boxart from Android Gallery (.nomedia)."
            "gamenative" in q || "pc" in q || "steam" in q -> "✦ Tap Sync PC Folder in Nova -> PC & Guides, or Batch CustomGames in System for sideloaded PC folders."
            "hotkey" in q || "control" in q -> "✦ ${prof.displayName}: ${prof.hotkeys.joinToString(" • ") { "${it.action}: ${it.combo}" }}"
            "temp" in q || "battery" in q || "ram" in q -> "✦ ${t.batteryPercent}% (${if (t.isCharging) "Charging" else "Battery"}), ${String.format(Locale.US, "%.1f°C", t.batteryTempC)}, ${String.format(Locale.US, "%.1f GB", t.freeRamGb)} RAM, ${String.format(Locale.US, "%.1f GB", t.internalFreeGb)} Free."
            "backup" in q || "save" in q || "vault" in q -> "✦ Last Vault: ${prefs.getLastBackupLabel()}. Autopilot auto-backups ${prefs.getVaultSourceFolders().size} folder(s) when saves change."
            else -> "✦ 100% free & offline! Ask about Cocoon folders, GameNative, hotkeys, RAM/temp, backups, or 'What should I play?'"
        }
    }
}

@Composable
fun NovaAvatarCanvas(mood: NovaMood, size: Dp = 72.dp) {
    val inf = rememberInfiniteTransition(label = "nova")
    val phase by inf.animateFloat(0f, 6.283f, infiniteRepeatable(tween(3200, easing = LinearEasing)), label = "p")
    val angle by inf.animateFloat(0f, 360f, infiniteRepeatable(tween(9000, easing = LinearEasing)), label = "a")
    var blink by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { while (true) { delay(3600L); blink = true; delay(130L); blink = false } }
    val core = when (mood) {
        NovaMood.SERENE -> GalaxyColors.StarlightCyan; NovaMood.HYPER_GAMING -> GalaxyColors.PulsarViolet
        NovaMood.THERMAL_ALERT -> GalaxyColors.SolarAmber; NovaMood.SCRAPE_GUARD -> GalaxyColors.AuroraGreen; NovaMood.VAULT_CELEBRATE -> GalaxyColors.SupernovaPink
    }
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val c = Offset(w / 2f, h / 2f + sin(phase) * (h * 0.045f)); val r = w * 0.25f
        drawCircle(Brush.radialGradient(listOf(core.copy(alpha = 0.45f), Color.Transparent), c, w * 0.48f), w * 0.48f, c)
        rotate(angle, c) { drawOval(core.copy(alpha = 0.65f), Offset(c.x - w * 0.40f, c.y - h * 0.14f), Size(w * 0.80f, h * 0.28f), style = Stroke(w * 0.028f)) }
        rotate(-angle * 0.7f + 55f, c) { drawOval(GalaxyColors.SupernovaPink.copy(alpha = 0.45f), Offset(c.x - w * 0.36f, c.y - h * 0.12f), Size(w * 0.72f, h * 0.24f), style = Stroke(w * 0.02f)) }
        drawCircle(Brush.radialGradient(listOf(Color(0xFF1E1B4B), Color(0xFF060818)), c, r), r, c)
        drawCircle(core, r, c, style = Stroke(w * 0.03f))
        val ex = r * 0.36f; val ey = c.y - r * 0.05f; val eh = if (blink) r * 0.06f else r * 0.28f; val ew = r * 0.18f
        drawRoundRect(core, Offset(c.x - ex - ew / 2f, ey - eh / 2f), Size(ew, eh), CornerRadius(ew, ew))
        drawRoundRect(core, Offset(c.x + ex - ew / 2f, ey - eh / 2f), Size(ew, eh), CornerRadius(ew, ew))
        drawCircle(Color.White, w * 0.032f, Offset(c.x + cos(phase * 1.5f) * (w * 0.38f), c.y + sin(phase * 1.5f) * (h * 0.30f)))
    }
}

@Composable
fun NovaMiniDockBar(mood: NovaMood, message: String, onOpenNova: () -> Unit) {
    Surface(Modifier.fillMaxWidth().clickable { onOpenNova() }, RoundedCornerShape(16.dp), Color(0xD90A0D22),
        border = BorderStroke(1.dp, Brush.linearGradient(listOf(GalaxyColors.StarlightCyan, GalaxyColors.PulsarViolet, GalaxyColors.SupernovaPink)))) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            NovaAvatarCanvas(mood, 48.dp); Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("✦ NOVA CO-PILOT", color = GalaxyColors.StarlightCyan, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp)
                Text(message, color = GalaxyColors.TextPrimary, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 2)
            }
        }
    }
}
