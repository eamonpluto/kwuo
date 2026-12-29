package dev.kwuo.app

import android.content.Context
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

/**
 * Bundled monospace font with complete box-drawing (U+2500..U+257F) and block-element
 * (U+2580..U+259F) glyph coverage so tables, progress bars, and TUI banners render cleanly.
 */
val KwuoMonoFont: FontFamily = FontFamily(
    Font(R.font.dejavu_sans_mono, FontWeight.Normal),
    Font(R.font.dejavu_sans_mono_bold, FontWeight.Bold),
)

enum class KwuoThemeId(val label: String) {
    DARK("Dark"),
    LIGHT("Light"),
    MIDNIGHT("Midnight"),
    AMOLED("AMOLED"),
}

@Immutable
data class KwuoPalette(
    val id: KwuoThemeId,
    val background: Color,
    val surface: Color,
    val surfaceAlt: Color,
    val userBubble: Color,
    val userBubbleText: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val accent: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val isLight: Boolean = false,
)

object KwuoThemes {
    val DARK = KwuoPalette(
        id = KwuoThemeId.DARK,
        background = Color(0xFF0E1116),
        surface = Color(0xFF161B22),
        surfaceAlt = Color(0xFF1E242E),
        userBubble = Color(0xFF1F6FEB),
        userBubbleText = Color(0xFFFFFFFF),
        textPrimary = Color(0xFFE6EDF3),
        textMuted = Color(0xFF8B949E),
        accent = Color(0xFF58A6FF),
        success = Color(0xFF3FB950),
        warning = Color(0xFFD29922),
        danger = Color(0xFFF85149),
    )

    val LIGHT = KwuoPalette(
        id = KwuoThemeId.LIGHT,
        background = Color(0xFFF6F8FA),
        surface = Color(0xFFFFFFFF),
        surfaceAlt = Color(0xFFECEFF3),
        userBubble = Color(0xFF1F6FEB),
        userBubbleText = Color(0xFFFFFFFF),
        textPrimary = Color(0xFF1F2328),
        textMuted = Color(0xFF656D76),
        accent = Color(0xFF0969DA),
        success = Color(0xFF1A7F37),
        warning = Color(0xFF9A6700),
        danger = Color(0xFFCF222E),
        isLight = true,
    )

    val MIDNIGHT = KwuoPalette(
        id = KwuoThemeId.MIDNIGHT,
        background = Color(0xFF0B1020),
        surface = Color(0xFF131A30),
        surfaceAlt = Color(0xFF1B2440),
        userBubble = Color(0xFF4F6DF5),
        userBubbleText = Color(0xFFFFFFFF),
        textPrimary = Color(0xFFE8ECF8),
        textMuted = Color(0xFF8C96B8),
        accent = Color(0xFF7B93FF),
        success = Color(0xFF3DD68C),
        warning = Color(0xFFF0B429),
        danger = Color(0xFFFF6B6B),
    )

    val AMOLED = KwuoPalette(
        id = KwuoThemeId.AMOLED,
        background = Color(0xFF000000),
        surface = Color(0xFF101010),
        surfaceAlt = Color(0xFF1A1A1A),
        userBubble = Color(0xFF2563EB),
        userBubbleText = Color(0xFFFFFFFF),
        textPrimary = Color(0xFFF3F4F6),
        textMuted = Color(0xFF9CA3AF),
        accent = Color(0xFF60A5FA),
        success = Color(0xFF4ADE80),
        warning = Color(0xFFFACC15),
        danger = Color(0xFFF87171),
    )

    fun byId(id: KwuoThemeId): KwuoPalette = when (id) {
        KwuoThemeId.DARK -> DARK
        KwuoThemeId.LIGHT -> LIGHT
        KwuoThemeId.MIDNIGHT -> MIDNIGHT
        KwuoThemeId.AMOLED -> AMOLED
    }

    fun toColorScheme(p: KwuoPalette): ColorScheme =
        if (p.isLight) {
            lightColorScheme(
                background = p.background,
                surface = p.surface,
                surfaceVariant = p.surfaceAlt,
                primary = p.userBubble,
                onPrimary = p.userBubbleText,
                primaryContainer = p.userBubble.copy(alpha = 0.14f),
                onPrimaryContainer = p.accent,
                secondaryContainer = p.surfaceAlt,
                onSecondaryContainer = p.textPrimary,
                onBackground = p.textPrimary,
                onSurface = p.textPrimary,
                onSurfaceVariant = p.textMuted,
                outline = p.textMuted.copy(alpha = 0.25f),
                outlineVariant = p.textMuted.copy(alpha = 0.14f),
                error = p.danger,
            )
        } else {
            darkColorScheme(
                background = p.background,
                surface = p.surface,
                surfaceVariant = p.surfaceAlt,
                primary = p.userBubble,
                onPrimary = p.userBubbleText,
                primaryContainer = p.userBubble.copy(alpha = 0.22f),
                onPrimaryContainer = p.accent,
                secondaryContainer = p.surfaceAlt,
                onSecondaryContainer = p.textPrimary,
                onBackground = p.textPrimary,
                onSurface = p.textPrimary,
                onSurfaceVariant = p.textMuted,
                outline = p.textMuted.copy(alpha = 0.28f),
                outlineVariant = p.textMuted.copy(alpha = 0.16f),
                error = p.danger,
            )
        }
}

class KwuoPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("kwuo_prefs", Context.MODE_PRIVATE)

    fun getTheme(): KwuoThemeId {
        val raw = prefs.getString("theme", KwuoThemeId.DARK.name)
        return runCatching { KwuoThemeId.valueOf(raw ?: "") }.getOrDefault(KwuoThemeId.DARK)
    }

    fun setTheme(id: KwuoThemeId) {
        prefs.edit().putString("theme", id.name).apply()
    }

    fun hasSmartMatchConsent(): Boolean = prefs.getBoolean("smart_match_consent", false)

    fun setSmartMatchConsent(consented: Boolean) {
        prefs.edit().putBoolean("smart_match_consent", consented).apply()
    }

    fun isSmartMatchEnabled(): Boolean =
        prefs.getBoolean("smart_match", false) && hasSmartMatchConsent()

    fun setSmartMatchEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("smart_match", enabled && hasSmartMatchConsent()).apply()
    }

    fun getOrCreateInstallId(): String {
        val existing = prefs.getString("smart_match_install_id", null)
        if (!existing.isNullOrBlank()) return existing
        val created = java.util.UUID.randomUUID().toString()
        prefs.edit().putString("smart_match_install_id", created).apply()
        return created
    }

    fun getTerminalFontSizeSp(): Float = prefs.getFloat("terminal_font_size_sp", 13f).coerceIn(8f, 32f)

    fun setTerminalFontSizeSp(sizeSp: Float) {
        prefs.edit().putFloat("terminal_font_size_sp", sizeSp.coerceIn(8f, 32f)).apply()
    }

    fun isAutoAltScreenEnabled(): Boolean = prefs.getBoolean("auto_alt_screen", true)

    fun setAutoAltScreenEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("auto_alt_screen", enabled).apply()
    }
}
