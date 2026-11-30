package com.agentdroid.app.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

enum class ThemeToneGroup(val label: String) {
    LIGHT("亮色系"),
    WARM("暖色系"),
    DARK("暗色系")
}

@Immutable
data class AppThemePalette(
    val isDark: Boolean,
    val bgDeep: Color,
    val surfaceCard: Color,
    val surfaceElevated: Color,
    val surfaceGlass: Color,
    val surfaceGlassHighlight: Color,
    val surfaceCode: Color,
    val borderHair: Color,
    val borderSpec: Color,
    val borderSubtle: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accentBlue: Color,
    val onAccent: Color,
    val accentGlow: Color,
    val accentContainer: Color,
    val onAccentContainer: Color,
    val userBubbleStart: Color,
    val userBubbleEnd: Color,
    val cyan: Color,
    val cyanBg: Color,
    val semanticGreen: Color,
    val semanticGreenBg: Color,
    val semanticAmber: Color,
    val semanticAmberBg: Color,
    val semanticRed: Color,
    val semanticRedBg: Color,
    val summaryPurpleBg: Color,
    val summaryPurpleInk: Color
) {
    fun toMaterialColorScheme(): ColorScheme = if (isDark) {
        darkColorScheme(
            primary = accentBlue,
            onPrimary = onAccent,
            primaryContainer = accentContainer,
            onPrimaryContainer = onAccentContainer,
            secondary = cyan,
            onSecondary = Color(0xFF051A1C),
            tertiary = semanticAmber,
            tertiaryContainer = summaryPurpleBg,
            onTertiaryContainer = summaryPurpleInk,
            background = bgDeep,
            onBackground = textPrimary,
            surface = surfaceCard,
            onSurface = textPrimary,
            surfaceVariant = surfaceElevated,
            onSurfaceVariant = textSecondary,
            surfaceContainerHigh = surfaceElevated,
            outline = borderSubtle,
            error = semanticRed,
            errorContainer = semanticRedBg,
            onErrorContainer = Color(0xFFFFD8DF)
        )
    } else {
        lightColorScheme(
            primary = accentBlue,
            onPrimary = onAccent,
            primaryContainer = accentContainer,
            onPrimaryContainer = onAccentContainer,
            secondary = cyan,
            onSecondary = Color.White,
            tertiary = semanticAmber,
            tertiaryContainer = summaryPurpleBg,
            onTertiaryContainer = summaryPurpleInk,
            background = bgDeep,
            onBackground = textPrimary,
            surface = surfaceCard,
            onSurface = textPrimary,
            surfaceVariant = surfaceElevated,
            onSurfaceVariant = textSecondary,
            surfaceContainerHigh = surfaceElevated,
            outline = borderSubtle,
            error = semanticRed,
            errorContainer = semanticRedBg,
            onErrorContainer = semanticRed
        )
    }
}

enum class AppThemeId(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val group: ThemeToneGroup,
    val palette: AppThemePalette
) {
    // ── Dark ───────────────────────────────────────────────────────────────
    OBSIDIAN_NIGHT(
        id = "obsidian_night",
        displayName = "曜石黑夜",
        subtitle = "深邃冷灰 · Linear 暗夜风格",
        group = ThemeToneGroup.DARK,
        palette = AppThemePalette(
            isDark = true,
            bgDeep = Color(0xFF080A0F),
            surfaceCard = Color(0xFF0E1118),
            surfaceElevated = Color(0xFF141824),
            surfaceGlass = Color(0xEB121621),
            surfaceGlassHighlight = Color(0x09FFFFFF),
            surfaceCode = Color(0xFF0A0D14),
            borderHair = Color(0x14FFFFFF),
            borderSpec = Color(0x24FFFFFF),
            borderSubtle = Color(0xFF232836),
            textPrimary = Color(0xFFEEF1F8),
            textSecondary = Color(0xFF9AA3B8),
            textMuted = Color(0xFF646D82),
            accentBlue = Color(0xFF7AA2F7),
            onAccent = Color(0xFF071124),
            accentGlow = Color(0x2E7AA2F7),
            accentContainer = Color(0xFF182440),
            onAccentContainer = Color(0xFFDCE8FF),
            userBubbleStart = Color(0xFF1B2847),
            userBubbleEnd = Color(0xFF141D35),
            cyan = Color(0xFF5CE1E6),
            cyanBg = Color(0x1C5CE1E6),
            semanticGreen = Color(0xFF6EE7B7),
            semanticGreenBg = Color(0x1C6EE7B7),
            semanticAmber = Color(0xFFF5C06F),
            semanticAmberBg = Color(0x1FF5C06F),
            semanticRed = Color(0xFFF87171),
            semanticRedBg = Color(0x1FF87171),
            summaryPurpleBg = Color(0x18C4B5FD),
            summaryPurpleInk = Color(0xFFC4B5FD)
        )
    ),

    // ── Light Series (亮色系) ──────────────────────────────────────────────
    DAYLIGHT_CRISP(
        id = "daylight_crisp",
        displayName = "晴空极简",
        subtitle = "通透冷白 · 蓝宝石高对比",
        group = ThemeToneGroup.LIGHT,
        palette = AppThemePalette(
            isDark = false,
            bgDeep = Color(0xFFF4F7FB),
            surfaceCard = Color(0xFFFFFFFF),
            surfaceElevated = Color(0xFFEAF0F8),
            surfaceGlass = Color(0xF2FFFFFF),
            surfaceGlassHighlight = Color(0x140F172A),
            surfaceCode = Color(0xFFEEF2F8),
            borderHair = Color(0x160F172A),
            borderSpec = Color(0x260F172A),
            borderSubtle = Color(0xFFD6DFEC),
            textPrimary = Color(0xFF0F172A),
            textSecondary = Color(0xFF475569),
            textMuted = Color(0xFF64748B),
            accentBlue = Color(0xFF2563EB),
            onAccent = Color(0xFFFFFFFF),
            accentGlow = Color(0x1F2563EB),
            accentContainer = Color(0xFFDBEAFE),
            onAccentContainer = Color(0xFF1E3A8A),
            userBubbleStart = Color(0xFFE0ECFF),
            userBubbleEnd = Color(0xFFEDF4FF),
            cyan = Color(0xFF0284C7),
            cyanBg = Color(0x1A0284C7),
            semanticGreen = Color(0xFF059669),
            semanticGreenBg = Color(0x1A059669),
            semanticAmber = Color(0xFFD97706),
            semanticAmberBg = Color(0x1AD97706),
            semanticRed = Color(0xFFDC2626),
            semanticRedBg = Color(0x1ADC2626),
            summaryPurpleBg = Color(0x1A7C3AED),
            summaryPurpleInk = Color(0xFF6D28D9)
        )
    ),

    MINT_BREEZE(
        id = "mint_breeze",
        displayName = "清风薄荷",
        subtitle = "淡雅鼠尾草 · 清爽护眼亮色",
        group = ThemeToneGroup.LIGHT,
        palette = AppThemePalette(
            isDark = false,
            bgDeep = Color(0xFFF1F8F5),
            surfaceCard = Color(0xFFFFFFFF),
            surfaceElevated = Color(0xFFE4F2EC),
            surfaceGlass = Color(0xF2FBFEFC),
            surfaceGlassHighlight = Color(0x140D3B2E),
            surfaceCode = Color(0xFFE9F4EF),
            borderHair = Color(0x160D3B2E),
            borderSpec = Color(0x260D3B2E),
            borderSubtle = Color(0xFFCDE2D8),
            textPrimary = Color(0xFF0F241E),
            textSecondary = Color(0xFF3D5C52),
            textMuted = Color(0xFF5F7D73),
            accentBlue = Color(0xFF0D9488),
            onAccent = Color(0xFFFFFFFF),
            accentGlow = Color(0x1F0D9488),
            accentContainer = Color(0xFFCCFBF1),
            onAccentContainer = Color(0xFF115E59),
            userBubbleStart = Color(0xFFD8F3EA),
            userBubbleEnd = Color(0xFFE8F8F2),
            cyan = Color(0xFF0891B2),
            cyanBg = Color(0x1A0891B2),
            semanticGreen = Color(0xFF15803D),
            semanticGreenBg = Color(0x1A15803D),
            semanticAmber = Color(0xFFB45309),
            semanticAmberBg = Color(0x1AB45309),
            semanticRed = Color(0xFFDC2626),
            semanticRedBg = Color(0x1ADC2626),
            summaryPurpleBg = Color(0x1A6D28D9),
            summaryPurpleInk = Color(0xFF5B21B6)
        )
    ),

    // ── Warm Series (暖色系) ───────────────────────────────────────────────
    WARM_PAPER(
        id = "warm_paper",
        displayName = "暖纸书卷",
        subtitle = "米白羊皮纸 · 陶土暖棕阅读感",
        group = ThemeToneGroup.WARM,
        palette = AppThemePalette(
            isDark = false,
            bgDeep = Color(0xFFFAF6F0),
            surfaceCard = Color(0xFFFFFDF9),
            surfaceElevated = Color(0xFFF2EAE0),
            surfaceGlass = Color(0xF2FFFDF9),
            surfaceGlassHighlight = Color(0x142B2118),
            surfaceCode = Color(0xFFF3ECE2),
            borderHair = Color(0x172B2118),
            borderSpec = Color(0x282B2118),
            borderSubtle = Color(0xFFE2D6C6),
            textPrimary = Color(0xFF2B2118),
            textSecondary = Color(0xFF665647),
            textMuted = Color(0xFF8C7A68),
            accentBlue = Color(0xFFC26D3A),
            onAccent = Color(0xFFFFFFFF),
            accentGlow = Color(0x22C26D3A),
            accentContainer = Color(0xFFFCE7D6),
            onAccentContainer = Color(0xFF7C3A16),
            userBubbleStart = Color(0xFFF7E5D5),
            userBubbleEnd = Color(0xFFFCF1E6),
            cyan = Color(0xFF0F766E),
            cyanBg = Color(0x1A0F766E),
            semanticGreen = Color(0xFF2F7D4C),
            semanticGreenBg = Color(0x1A2F7D4C),
            semanticAmber = Color(0xFFB45309),
            semanticAmberBg = Color(0x1AB45309),
            semanticRed = Color(0xFFC53030),
            semanticRedBg = Color(0x1AC53030),
            summaryPurpleBg = Color(0x1A805AD5),
            summaryPurpleInk = Color(0xFF6B46C1)
        )
    ),

    AMBER_LATTE(
        id = "amber_latte",
        displayName = "焦糖拿铁",
        subtitle = "燕麦奶咖 · 琥珀金秋暖光",
        group = ThemeToneGroup.WARM,
        palette = AppThemePalette(
            isDark = false,
            bgDeep = Color(0xFFFBF4E8),
            surfaceCard = Color(0xFFFFFCF5),
            surfaceElevated = Color(0xFFF3E7D2),
            surfaceGlass = Color(0xF2FFFCF5),
            surfaceGlassHighlight = Color(0x14332211),
            surfaceCode = Color(0xFFF5EBD8),
            borderHair = Color(0x18332211),
            borderSpec = Color(0x28332211),
            borderSubtle = Color(0xFFE5D2B5),
            textPrimary = Color(0xFF2E1F11),
            textSecondary = Color(0xFF6B533B),
            textMuted = Color(0xFF917558),
            accentBlue = Color(0xFFB45309),
            onAccent = Color(0xFFFFFFFF),
            accentGlow = Color(0x22B45309),
            accentContainer = Color(0xFFFEF3C7),
            onAccentContainer = Color(0xFF78350F),
            userBubbleStart = Color(0xFFFAE6C3),
            userBubbleEnd = Color(0xFFFDF1DC),
            cyan = Color(0xFF0E7490),
            cyanBg = Color(0x1A0E7490),
            semanticGreen = Color(0xFF15803D),
            semanticGreenBg = Color(0x1A15803D),
            semanticAmber = Color(0xFFA16207),
            semanticAmberBg = Color(0x1AA16207),
            semanticRed = Color(0xFFB91C1C),
            semanticRedBg = Color(0x1AB91C1C),
            summaryPurpleBg = Color(0x1A7E22CE),
            summaryPurpleInk = Color(0xFF6B21A8)
        )
    ),

    ROSE_LINEN(
        id = "rose_linen",
        displayName = "晚霞亚麻",
        subtitle = "柔雾杏粉 · 蔷薇木质感暖调",
        group = ThemeToneGroup.WARM,
        palette = AppThemePalette(
            isDark = false,
            bgDeep = Color(0xFFFCF5F4),
            surfaceCard = Color(0xFFFFFCFB),
            surfaceElevated = Color(0xFFF6E7E5),
            surfaceGlass = Color(0xF2FFFCFB),
            surfaceGlassHighlight = Color(0x14311A1F),
            surfaceCode = Color(0xFFF7EAE8),
            borderHair = Color(0x17311A1F),
            borderSpec = Color(0x26311A1F),
            borderSubtle = Color(0xFFE8D1CE),
            textPrimary = Color(0xFF2E191E),
            textSecondary = Color(0xFF6E4C54),
            textMuted = Color(0xFF947078),
            accentBlue = Color(0xFFC2415C),
            onAccent = Color(0xFFFFFFFF),
            accentGlow = Color(0x22C2415C),
            accentContainer = Color(0xFFFFE4E8),
            onAccentContainer = Color(0xFF881337),
            userBubbleStart = Color(0xFFFCE0E4),
            userBubbleEnd = Color(0xFFFEEEF0),
            cyan = Color(0xFF0F766E),
            cyanBg = Color(0x1A0F766E),
            semanticGreen = Color(0xFF15803D),
            semanticGreenBg = Color(0x1A15803D),
            semanticAmber = Color(0xFFB45309),
            semanticAmberBg = Color(0x1AB45309),
            semanticRed = Color(0xFFBE123C),
            semanticRedBg = Color(0x1ABE123C),
            summaryPurpleBg = Color(0x1A9333EA),
            summaryPurpleInk = Color(0xFF7E22CE)
        )
    );

    companion object {
        fun fromId(raw: String?): AppThemeId =
            entries.firstOrNull { it.id == raw || it.name == raw } ?: OBSIDIAN_NIGHT
    }
}

val LocalAppPalette = staticCompositionLocalOf { AppThemeId.OBSIDIAN_NIGHT.palette }

/**
 * Snapshot-backed dynamic color tokens: reading any property inside Compose UI or DrawScope
 * automatically subscribes to theme changes without needing @Composable getters.
 */
object ObsidianColors {
    private var activePalette by mutableStateOf(AppThemeId.OBSIDIAN_NIGHT.palette)

    fun setActiveTheme(themeId: AppThemeId) {
        if (activePalette != themeId.palette) {
            activePalette = themeId.palette
        }
    }

    val isDark: Boolean get() = activePalette.isDark
    val BgDeep: Color get() = activePalette.bgDeep
    val BgCanvas: Color get() = activePalette.bgDeep
    val SurfaceCard: Color get() = activePalette.surfaceCard
    val SurfaceElevated: Color get() = activePalette.surfaceElevated
    val SurfaceGlass: Color get() = activePalette.surfaceGlass
    val SurfaceGlassHighlight: Color get() = activePalette.surfaceGlassHighlight
    val SurfaceCode: Color get() = activePalette.surfaceCode

    val BorderHair: Color get() = activePalette.borderHair
    val BorderSpec: Color get() = activePalette.borderSpec
    val BorderSubtle: Color get() = activePalette.borderSubtle

    val TextPrimary: Color get() = activePalette.textPrimary
    val TextSecondary: Color get() = activePalette.textSecondary
    val TextMuted: Color get() = activePalette.textMuted

    val AccentBlue: Color get() = activePalette.accentBlue
    val OnAccent: Color get() = activePalette.onAccent
    val AccentGlow: Color get() = activePalette.accentGlow
    val AccentContainer: Color get() = activePalette.accentContainer
    val UserBubbleStart: Color get() = activePalette.userBubbleStart
    val UserBubbleEnd: Color get() = activePalette.userBubbleEnd

    val Cyan: Color get() = activePalette.cyan
    val CyanBg: Color get() = activePalette.cyanBg
    val SemanticGreen: Color get() = activePalette.semanticGreen
    val SemanticGreenBg: Color get() = activePalette.semanticGreenBg
    val SemanticAmber: Color get() = activePalette.semanticAmber
    val SemanticAmberBg: Color get() = activePalette.semanticAmberBg
    val SemanticRed: Color get() = activePalette.semanticRed
    val SemanticRedBg: Color get() = activePalette.semanticRedBg
    val SummaryPurpleBg: Color get() = activePalette.summaryPurpleBg
    val SummaryPurpleInk: Color get() = activePalette.summaryPurpleInk
}

@Composable
fun ObsidianTheme(
    themeId: AppThemeId = AppThemeId.OBSIDIAN_NIGHT,
    content: @Composable () -> Unit
) {
    ObsidianColors.setActiveTheme(themeId)
    SideEffect {
        ObsidianColors.setActiveTheme(themeId)
    }
    CompositionLocalProvider(LocalAppPalette provides themeId.palette) {
        MaterialTheme(
            colorScheme = themeId.palette.toMaterialColorScheme(),
            content = content
        )
    }
}
