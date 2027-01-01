package dev.highlights.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.text.platform.SystemFont
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.highlights.core.i18n.I18n
import java.awt.GraphicsEnvironment
import java.io.File
import java.util.Locale

/** Couleurs d'un thème. Les contrastes de chaque texte sur chacun de ses fonds sont vérifiés par `ThemeTest`. */
@Immutable
class ThemeColors(
    val background: Color,
    val surface: Color,
    val surfaceHigh: Color,
    val outline: Color,
    val text: Color,
    val textMuted: Color,
    /** Actions : un seul aplat vif par écran. */
    val accent: Color,
    val onAccent: Color,
    /** Chiffres, barres et confirmations. */
    val secondary: Color,
    /** Loin de l'accent : en rouge, le danger se confondait avec les boutons de Pétrole. */
    val danger: Color,
    val success: Color = secondary,
    val light: Boolean = false,
)

/** Thèmes au choix dans les réglages ; [id] : enregistré (`theme.json`) et clé du nom (`ui.theme.<id>`). */
enum class AppTheme(val id: String, val colors: ThemeColors) {
    /** Choisi par l'utilisateur le 01/01/2027, celui d'office. */
    PETROL(
        "petrol",
        ThemeColors(
            background = Color(0xFF071B1F), surface = Color(0xFF0D292F), surfaceHigh = Color(0xFF16393F), outline = Color(0xFF28505A),
            text = Color(0xFFEEF7F4), textMuted = Color(0xFF9BBABA), accent = Color(0xFFFF6A55), onAccent = Color(0xFF2A0803),
            secondary = Color(0xFF86E3CF), danger = Color(0xFFFFB84D),
        ),
    ),
    PLUM(
        "plum",
        ThemeColors(
            background = Color(0xFF1B0D1E), surface = Color(0xFF2A152E), surfaceHigh = Color(0xFF3B2040), outline = Color(0xFF573660),
            text = Color(0xFFFBF0F5), textMuted = Color(0xFFC3A5C0), accent = Color(0xFFFF5C92), onAccent = Color(0xFF2B0012),
            secondary = Color(0xFFFFCA5F), danger = Color(0xFFFF9D6B), success = Color(0xFF7FE0A8),
        ),
    ),
    MIDNIGHT(
        "midnight",
        ThemeColors(
            background = Color(0xFF0B1026), surface = Color(0xFF131A38), surfaceHigh = Color(0xFF1F294F), outline = Color(0xFF38457A),
            text = Color(0xFFEFF2FF), textMuted = Color(0xFFA5B0D9), accent = Color(0xFFFFD23F), onAccent = Color(0xFF241B00),
            secondary = Color(0xFF7CC4FF), danger = Color(0xFFFF9489), success = Color(0xFF7FE0B4),
        ),
    ),
    CARBON(
        "carbon",
        ThemeColors(
            background = Color(0xFF101112), surface = Color(0xFF1A1C1E), surfaceHigh = Color(0xFF282B2E), outline = Color(0xFF45494E),
            text = Color(0xFFF4F5F5), textMuted = Color(0xFFABB0B5), accent = Color(0xFFB4F04A), onAccent = Color(0xFF142000),
            secondary = Color(0xFF8FCBFF), danger = Color(0xFFFF9173), success = Color(0xFF8EE6A0),
        ),
    ),
    LIGHT(
        "light",
        ThemeColors(
            background = Color(0xFFECEEF1), surface = Color(0xFFFFFFFF), surfaceHigh = Color(0xFFDFE2E8), outline = Color(0xFFC3C8D1),
            text = Color(0xFF14161C), textMuted = Color(0xFF505766), accent = Color(0xFF2A35E8), onAccent = Color(0xFFFFFFFF),
            secondary = Color(0xFF07705A), danger = Color(0xFFA3341B), light = true,
        ),
    ),
    SAND(
        "sand",
        ThemeColors(
            background = Color(0xFFF2EADB), surface = Color(0xFFFFFBF2), surfaceHigh = Color(0xFFE6DBC6), outline = Color(0xFFCDBE9F),
            text = Color(0xFF2A2118), textMuted = Color(0xFF635543), accent = Color(0xFFA83216), onAccent = Color(0xFFFFFFFF),
            secondary = Color(0xFF1B6454), danger = Color(0xFF7A4E00), light = true,
        ),
    ),
    ;

    companion object {
        fun byId(id: String?): AppTheme = entries.firstOrNull { it.id == id } ?: PETROL
    }
}

/**
 * Couleurs du thème en cours. [theme] est un état Compose : tout ce qui lit une couleur pendant la composition ou le
 * dessin suit un changement, fenêtres déjà ouvertes comprises. Ne jamais garder une couleur dans un `val` de fichier ni
 * dans un `remember` : elle resterait celle du thème précédent.
 */
object Palette {
    var theme: AppTheme by mutableStateOf(AppTheme.PETROL)

    private val c get() = theme.colors
    val light get() = c.light
    val background get() = c.background
    val surface get() = c.surface
    val surfaceHigh get() = c.surfaceHigh
    val outline get() = c.outline
    /** Fond des boutons secondaires et des puces, à poser sur n'importe lequel des trois fonds. */
    val control get() = c.text.copy(alpha = 0.1f)
    val accent get() = c.accent
    val onAccent get() = c.onAccent
    val accentSoft get() = c.accent.copy(alpha = 0.2f)
    val cyan get() = c.secondary
    val text get() = c.text
    val textMuted get() = c.textMuted
    val danger get() = c.danger
    val success get() = c.success
    val disabledSegment get() = c.text.copy(alpha = 0.13f)
}

/** Couleurs de Material remplacées par celles du thème ; les siennes ne restent que pour ce qui n'est pas nommé ici. */
private fun colorScheme(): ColorScheme = (if (Palette.light) lightColorScheme() else darkColorScheme()).copy(
    primary = Palette.accent,
    onPrimary = Palette.onAccent,
    primaryContainer = Palette.accentSoft,
    onPrimaryContainer = Palette.accent,
    secondary = Palette.cyan,
    onSecondary = Palette.background,
    // Choix en cours des boutons segmentés : sans eux, Material met son gris-violet.
    secondaryContainer = Palette.text,
    onSecondaryContainer = Palette.background,
    tertiary = Palette.cyan,
    onTertiary = Palette.background,
    tertiaryContainer = Palette.surfaceHigh,
    onTertiaryContainer = Palette.text,
    background = Palette.background,
    onBackground = Palette.text,
    surface = Palette.surface,
    onSurface = Palette.text,
    surfaceVariant = Palette.surfaceHigh,
    onSurfaceVariant = Palette.textMuted,
    surfaceTint = Palette.surfaceHigh,
    surfaceBright = Palette.surfaceHigh,
    surfaceDim = Palette.background,
    surfaceContainerLowest = Palette.background,
    surfaceContainerLow = Palette.surface,
    // Menus déroulants un cran plus clairs que les dialogues, qui peuvent en ouvrir.
    surfaceContainer = Palette.surfaceHigh,
    surfaceContainerHigh = Palette.surface,
    surfaceContainerHighest = Palette.surfaceHigh,
    inverseSurface = Palette.text,
    inverseOnSurface = Palette.background,
    outline = Palette.outline,
    outlineVariant = Palette.outline,
    error = Palette.danger,
    onError = Palette.background,
)

private fun typography(family: FontFamily, display: FontFamily) = Typography(
    headlineLarge = TextStyle(fontFamily = display, fontSize = 42.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold),
    headlineMedium = TextStyle(fontFamily = display, fontSize = 34.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold),
    headlineSmall = TextStyle(fontFamily = display, fontSize = 27.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontFamily = display, fontSize = 23.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontFamily = family, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontFamily = family, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.4.sp),
    bodyLarge = TextStyle(fontFamily = family, fontSize = 14.sp),
    bodyMedium = TextStyle(fontFamily = family, fontSize = 13.sp),
    bodySmall = TextStyle(fontFamily = family, fontSize = 12.sp),
    labelLarge = TextStyle(fontFamily = family, fontSize = 13.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontFamily = family, fontSize = 12.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontFamily = family, fontSize = 11.sp, fontWeight = FontWeight.Medium),
)

/** Thème de l'application ; la police suit la langue de l'interface (voir [UiFonts]), relue quand elle change. */
@Composable
fun HighlightsTheme(content: @Composable () -> Unit) {
    val language = I18n.locale.language
    val display = remember(language) { UiFonts.display(language) }
    val colors = remember(Palette.theme) { colorScheme() }
    val typography = remember(language) { typography(UiFonts.forLanguage(language), display) }
    CompositionLocalProvider(LocalDisplayFamily provides display) { MaterialTheme(colorScheme = colors, typography = typography, content = content) }
}

private val LocalDisplayFamily = staticCompositionLocalOf<FontFamily> { FontFamily.Default }

/** Gros chiffres et titres, serrés comme un tableau de scores ([UiFonts.display]). */
@Composable
@ReadOnlyComposable
fun display(size: TextUnit): TextStyle = TextStyle(fontFamily = LocalDisplayFamily.current, fontSize = size, lineHeight = size, fontWeight = FontWeight.Bold)

/**
 * Police de l'interface. En latin, cyrillique, etc. : celle de Compose, comme avant. En chinois, japonais et coréen,
 * la police par défaut n'a pas ces caractères et Skia les cherche glyphe par glyphe dans les polices du système : les
 * idéogrammes communs au japonais venaient de Yu Gothic (avec un gras), les caractères simplifiés seuls (统, 计) d'une
 * autre police sans gras, d'où « 搜索 » en gras à côté de « 统计 » maigre sur deux boutons identiques. Une famille
 * explicite par langue, celle de l'interface de Windows 10/11, donne une seule source et de vrais gras.
 *
 * Par nom de famille ([SystemFont]) et non par fichier : `YuGothR.ttc` s'ouvre sur sa première police, Yu Gothic, aux
 * kana espacés pleine chasse et plus maigre que « Yu Gothic UI », la police des menus de Windows rangée plus loin dans
 * le même fichier. Skia prend dans la famille la graisse la plus proche de chacune de celles du thème (400, 500, 600,
 * 700). Famille absente (autre système) : police par défaut, comme avant.
 */
object UiFonts {
    private val WEIGHTS = listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold)

    /** Famille de l'interface de Windows pour [language], null hors chinois, japonais, coréen. */
    internal fun family(language: String): String? = when (language) {
        "zh" -> "Microsoft YaHei UI"
        "ja" -> "Yu Gothic UI"
        "ko" -> "Malgun Gothic"
        else -> null
    }

    private val installed: Set<String> by lazy {
        runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames(Locale.ROOT).toSet() }
            .getOrDefault(emptySet())
    }

    // SystemFont est marquée expérimentale depuis Compose 1.0 desktop ; seule façon de viser une police du système par nom.
    @OptIn(ExperimentalTextApi::class)
    fun forLanguage(language: String): FontFamily {
        val name = family(language)?.takeIf { it in installed } ?: return FontFamily.Default
        return FontFamily(WEIGHTS.map { SystemFont(name, it) })
    }

    /**
     * Titres et chiffres : Bahnschrift étroite et grasse, livrée avec Windows 10 et 11 (rien à embarquer), latin et
     * cyrillique. Ouverte par son fichier : c'est une police variable, et par son nom Windows n'en donne que la largeur
     * normale. Ailleurs, ou dans une langue qu'elle n'écrit pas, la police de l'interface.
     */
    fun display(language: String): FontFamily {
        if (family(language) != null) return forLanguage(language)
        val file = File(System.getenv("WINDIR") ?: "C:/Windows", "Fonts/bahnschrift.ttf")
        if (!file.isFile) return FontFamily.Default
        return FontFamily(Font(file, FontWeight.Bold, FontStyle.Normal, FontVariation.Settings(FontVariation.weight(700), FontVariation.width(75f))))
    }
}
