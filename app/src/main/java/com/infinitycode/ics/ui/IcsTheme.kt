package com.infinitycode.ics.ui

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.StatFs
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Infinity ICS design-system palette (from Infinity_ICS_Master_Prompt__2.json). */
object IcsColors {
    val Primary = Color(0xFF6750A4)
    val Secondary = Color(0xFF625B71)
    val Tertiary = Color(0xFF7D5260)
    val Background = Color(0xFFF8F5FF)
    val Surface = Color(0xFFFFFBFF)
    val Outline = Color(0xFF79747E)
    val EditorBg = Color(0xFF121018)
    val EditorSurface = Color(0xFF1B1725)
    val EditorAccent = Color(0xFFB78CFF)
    val Success = Color(0xFF2E7D32)
    val Warning = Color(0xFF8A5A00)
    val Error = Color(0xFFBA1A1A)
    val LavenderCard = Color(0xFFEADDFF)
    val LavenderSoft = Color(0xFFF1E9FF)
}

fun icsLightScheme() = lightColorScheme(
    primary = IcsColors.Primary,
    onPrimary = Color.White,
    primaryContainer = IcsColors.LavenderCard,
    onPrimaryContainer = Color(0xFF21005D),
    secondary = IcsColors.Secondary,
    tertiary = IcsColors.Tertiary,
    background = IcsColors.Background,
    onBackground = Color(0xFF1D1B20),
    surface = IcsColors.Surface,
    onSurface = Color(0xFF1D1B20),
    surfaceVariant = Color(0xFFE7E0EC),
    onSurfaceVariant = Color(0xFF49454F),
    outline = IcsColors.Outline,
    error = IcsColors.Error,
)

fun icsDarkScheme() = darkColorScheme(
    primary = IcsColors.EditorAccent,
    onPrimary = Color(0xFF381E72),
    primaryContainer = Color(0xFF4F378B),
    onPrimaryContainer = IcsColors.LavenderCard,
    secondary = Color(0xFFCCC2DC),
    tertiary = Color(0xFFEFB8C8),
    background = IcsColors.EditorBg,
    onBackground = Color(0xFFE6E0E9),
    surface = IcsColors.EditorSurface,
    onSurface = Color(0xFFE6E0E9),
    surfaceVariant = Color(0xFF49454F),
    onSurfaceVariant = Color(0xFFCAC4D0),
    outline = Color(0xFF938F99),
    error = Color(0xFFF2B8B5),
)

/** Infinity loop logo drawn with Compose Canvas (no new drawable resources). */
@Composable
fun IcsLogo(size: Dp = 72.dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = w * 0.13f
        val brush = Brush.linearGradient(
            colors = listOf(IcsColors.Primary, IcsColors.EditorAccent, Color(0xFF9A6BFF)),
            start = Offset(0f, h),
            end = Offset(w, 0f),
        )
        // Two overlapping loops forming an infinity symbol.
        val left = Path().apply {
            moveTo(w * 0.50f, h * 0.50f)
            cubicTo(w * 0.38f, h * 0.16f, w * 0.06f, h * 0.16f, w * 0.06f, h * 0.50f)
            cubicTo(w * 0.06f, h * 0.84f, w * 0.38f, h * 0.84f, w * 0.50f, h * 0.50f)
        }
        val right = Path().apply {
            moveTo(w * 0.50f, h * 0.50f)
            cubicTo(w * 0.62f, h * 0.16f, w * 0.94f, h * 0.16f, w * 0.94f, h * 0.50f)
            cubicTo(w * 0.94f, h * 0.84f, w * 0.62f, h * 0.84f, w * 0.50f, h * 0.50f)
        }
        drawPath(left, brush, style = Stroke(width = stroke, cap = StrokeCap.Round))
        drawPath(right, brush, style = Stroke(width = stroke, cap = StrokeCap.Round))
        drawCircle(color = IcsColors.Primary, radius = stroke * 0.42f, center = Offset(w * 0.5f, h * 0.5f))
    }
}

@Composable
fun IcsHeader(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    backIcon: ImageVector? = null,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null && backIcon != null) {
            IconButton(onClick = onBack) { Icon(backIcon, contentDescription = "Back") }
        } else {
            IcsLogo(size = 36.dp)
            Spacer(Modifier.width(10.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        trailing()
    }
}

@Composable
fun IcsCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    container: Color = MaterialTheme.colorScheme.surface,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Card(
        modifier = modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = container),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Box(Modifier.padding(16.dp)) { content() }
    }
}

@Composable
fun StatusDot(ok: Boolean?, modifier: Modifier = Modifier) {
    val color = when (ok) {
        true -> IcsColors.Success
        false -> IcsColors.Warning
        null -> IcsColors.Outline
    }
    Box(modifier.size(10.dp).clip(CircleShape).background(color))
}

@Composable
fun StatusRow(label: String, value: String, ok: Boolean?) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(ok)
        Spacer(Modifier.width(10.dp))
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun Badge(text: String, container: Color = IcsColors.LavenderSoft, content: Color = IcsColors.Primary) {
    Surface(shape = RoundedCornerShape(50), color = container) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = content,
        )
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 18.dp, bottom = 8.dp),
    )
}

@Composable
fun EmptyState(title: String, body: String) {
    IcsCard {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
            IcsLogo(size = 48.dp)
            Spacer(Modifier.height(10.dp))
            Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun ActionTile(icon: ImageVector, label: String, sub: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    IcsCard(modifier = modifier, onClick = onClick) {
        Column {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(IcsColors.LavenderSoft),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, contentDescription = label, tint = IcsColors.Primary) }
            Spacer(Modifier.height(10.dp))
            Text(label, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun GridRow(items: List<@Composable (Modifier) -> Unit>) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        items.forEach { item -> item(Modifier.weight(1f)) }
        if (items.size == 1) Spacer(Modifier.weight(1f))
    }
}

/** Local ICS preferences (onboarding, build provider, favorites, project metadata). */
class IcsPrefs(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("ics_prefs", Context.MODE_PRIVATE)

    var onboardingDone: Boolean
        get() = prefs.getBoolean("onboarding_done", false)
        set(v) = prefs.edit().putBoolean("onboarding_done", v).apply()

    /** "worker" | "eas" | "later" | "" (not chosen) */
    var buildProvider: String
        get() = prefs.getString("build_provider", "") ?: ""
        set(v) = prefs.edit().putString("build_provider", v).apply()

    fun providerLabel(): String = when (buildProvider) {
        "worker" -> "Self-hosted Linux worker (selected, not configured)"
        "eas" -> "Expo EAS (selected, not configured)"
        "later" -> "Decide later"
        else -> "No build provider configured"
    }

    fun favorites(): Set<String> = prefs.getStringSet("favorites", emptySet()) ?: emptySet()
    fun toggleFavorite(id: String): Set<String> {
        val next = favorites().toMutableSet()
        if (!next.add(id)) next.remove(id)
        prefs.edit().putStringSet("favorites", next).apply()
        return next
    }

    // Project metadata the engine has no fields for; keyed by project slug.
    fun meta(slug: String, key: String): String = prefs.getString("meta.$slug.$key", "") ?: ""
    fun setMeta(slug: String, key: String, value: String) =
        prefs.edit().putString("meta.$slug.$key", value).apply()

    fun feature(slug: String, key: String): Boolean = prefs.getBoolean("feat.$slug.$key", false)
    fun setFeature(slug: String, key: String, value: Boolean) =
        prefs.edit().putBoolean("feat.$slug.$key", value).apply()

    var buildVariant: String
        get() = prefs.getString("build_variant", "debug") ?: "debug"
        set(v) = prefs.edit().putString("build_variant", v).apply()

    var buildArtifact: String
        get() = prefs.getString("build_artifact", "apk") ?: "apk"
        set(v) = prefs.edit().putString("build_artifact", v).apply()

    fun dev(key: String): String = prefs.getString("dev.$key", "") ?: ""
    fun setDev(key: String, value: String) = prefs.edit().putString("dev.$key", value).apply()
}

@Composable
fun rememberIcsPrefs(): IcsPrefs {
    val context = LocalContext.current
    return remember(context) { IcsPrefs(context.applicationContext) }
}

fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
    else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
}

fun formatDate(ms: Long): String =
    if (ms <= 0) "Unknown" else SimpleDateFormat("d MMM yyyy, h:mm a", Locale.US).format(Date(ms))

fun freeSpaceBytes(dir: File): Long = runCatching {
    val stat = StatFs(dir.absolutePath)
    stat.availableBlocksLong * stat.blockSizeLong
}.getOrDefault(0L)

fun totalSpaceBytes(dir: File): Long = runCatching {
    val stat = StatFs(dir.absolutePath)
    stat.blockCountLong * stat.blockSizeLong
}.getOrDefault(0L)

fun appVersion(context: Context): String = runCatching {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    "${info.versionName ?: "?"} (${info.longVersionCode})"
}.getOrDefault("Unknown")

fun deviceSummary(): String {
    val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown ABI"
    return "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · $abi"
}

fun dirSizeBytes(root: File, capFiles: Int = 20000): Long {
    if (!root.exists()) return 0L
    var total = 0L
    var seen = 0
    root.walkTopDown().forEach { f ->
        if (seen++ > capFiles) return@forEach
        if (f.isFile) total += f.length()
    }
    return total
}
