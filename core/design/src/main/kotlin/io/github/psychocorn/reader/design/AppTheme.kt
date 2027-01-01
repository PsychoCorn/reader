package io.github.psychocorn.reader.design

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance

@JvmInline
value class AppThemeId(val value: String)

/**
 * Цветовые токены темы оболочки приложения.
 *
 * Это не тема документа: движок рендеринга по-прежнему получает
 * `ReaderTheme` в `RenderPreferences` и сам решает, как перекрашивать
 * документ.
 */
@Immutable
data class AppThemePalette(
    val backgroundTop: Color,
    val backgroundBottom: Color,
    val backgroundGlow: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val onSurface: Color,
    val onSurfaceMuted: Color,
    val accent: Color,
    val onAccent: Color,
    val accentSoft: Color,
    val outline: Color,
    val danger: Color,
    val onDanger: Color,
    /** Базовый цвет стекла и кнопок; прозрачность задают [AppThemeDefinition.glassTint] и [AppThemeDefinition.buttonTint]. */
    val glassBase: Color,
    val glassBorder: Color,
    val glassHighlight: Color,
)

/**
 * Пользовательская или встроенная тема оболочки.
 *
 * [glassTint] — шкала от 0 (почти прозрачное стекло) до 1 (полностью
 * тонированное) для панели меню. [buttonTint] — отдельная шкала для фона
 * кнопок и переключателей поверх содержимого документа: 0 — почти
 * прозрачный, 1 — полностью непрозрачный. Это адаптация персонализации
 * Liquid Glass из iOS 27 к Compose-оболочке, а не системный API iOS.
 * [cornerScale] масштабирует
 * скругления всех форм MaterialTheme. [fontFamilyId] и [fontScale] задают
 * типографику оболочки; [AppThemeState] умеет заменять их пользовательскими
 * переопределениями, не меняя остальные токены темы.
 */
@Immutable
data class AppThemeDefinition(
    val id: AppThemeId,
    val displayName: String,
    val isDark: Boolean,
    val isBuiltIn: Boolean = false,
    val colors: AppThemePalette,
    val glassTint: Float = AppThemePresets.DEFAULT_GLASS_TINT,
    val buttonTint: Float = AppThemePresets.DEFAULT_BUTTON_TINT,
    val cornerScale: Float = 1f,
    val fontFamilyId: AppFontId = AppFonts.DefaultId,
    val fontScale: Float = 1f,
) {
    init {
        require(id.value.isNotBlank()) { "Идентификатор темы не должен быть пустым" }
        require(displayName.isNotBlank()) { "Название темы не должно быть пустым" }
        require(glassTint.isFinite() && glassTint in 0f..1f) {
            "Тонировка стекла должна быть в диапазоне 0..1"
        }
        require(buttonTint.isFinite() && buttonTint in 0f..1f) {
            "Тонировка кнопок должна быть в диапазоне 0..1"
        }
        require(cornerScale.isFinite() && cornerScale in 0.5f..2f) {
            "Масштаб скруглений должен быть в диапазоне 0.5..2"
        }
        require(fontFamilyId.value.isNotBlank()) { "Идентификатор шрифта темы не должен быть пустым" }
        require(fontScale.isFinite() && fontScale in AppThemeLimits.MIN_FONT_SCALE..AppThemeLimits.MAX_FONT_SCALE) {
            "Масштаб шрифта должен быть в диапазоне ${AppThemeLimits.MIN_FONT_SCALE}..${AppThemeLimits.MAX_FONT_SCALE}"
        }
    }

    /** Возвращает копию темы с другим акцентом и вычисленным контрастным цветом текста. */
    fun withAccent(accent: Color): AppThemeDefinition {
        val onAccent = if (accent.luminance() > 0.52f) Color(0xFF111318) else Color.White
        val accentSoft = accent.copy(alpha = 0.20f).compositeOver(colors.surface)
        return copy(
            colors = colors.copy(
                accent = accent,
                onAccent = onAccent,
                accentSoft = accentSoft,
            ),
        )
    }
}

data class AppThemeAccentOption(
    val id: String,
    val displayName: String,
    val color: Color,
)

object AppThemeLimits {
    const val MIN_FONT_SCALE: Float = 0.75f
    const val MAX_FONT_SCALE: Float = 1.5f
    const val MIN_UI_FONT_SCALE: Float = 0.85f
    const val MAX_UI_FONT_SCALE: Float = 1.25f
}

/** Готовые акценты для быстрой персонализации без создания полной темы. */
object AppThemeAccents {
    val options: List<AppThemeAccentOption> = listOf(
        AppThemeAccentOption("blue", "Синий", Color(0xFF007AFF)),
        AppThemeAccentOption("indigo", "Индиго", Color(0xFF5856D6)),
        AppThemeAccentOption("mint", "Мята", Color(0xFF00A6A0)),
        AppThemeAccentOption("orange", "Оранжевый", Color(0xFFFF9500)),
        AppThemeAccentOption("pink", "Розовый", Color(0xFFFF2D55)),
        AppThemeAccentOption("graphite", "Графит", Color(0xFF8E8E93)),
    )
}

/**
 * Встроенные темы. По умолчанию используется [StandardLight] — светлая
 * адаптация уточнённого в iOS 27 Liquid Glass: воздушный фон, молочно-голубое
 * стекло, крупные скругления, системный синий акцент. В интерфейсе тема
 * называется «Стандартная», без упоминания iOS.
 */
object AppThemePresets {
    const val DEFAULT_GLASS_TINT: Float = 0.45f
    const val DEFAULT_BUTTON_TINT: Float = 0.85f

    val StandardLight: AppThemeDefinition = AppThemeDefinition(
        id = AppThemeId("standard-light"),
        displayName = "Стандартная",
        isDark = false,
        isBuiltIn = true,
        colors = AppThemePalette(
            backgroundTop = Color(0xFFF8FAFE),
            backgroundBottom = Color(0xFFE9EEF7),
            backgroundGlow = Color(0xFFD8E7FF),
            surface = Color(0xFFFFFFFF),
            surfaceVariant = Color(0xFFF1F4FA),
            onSurface = Color(0xFF16181D),
            onSurfaceMuted = Color(0xFF667085),
            accent = Color(0xFF007AFF),
            onAccent = Color(0xFFFFFFFF),
            accentSoft = Color(0xFFDCEBFF),
            outline = Color(0xFFB9C4D5),
            danger = Color(0xFFFF3B30),
            onDanger = Color(0xFFFFFFFF),
            glassBase = Color(0xFFF6FAFF),
            glassBorder = Color(0xFFAFC0D8),
            glassHighlight = Color(0xFFFFFFFF),
        ),
        glassTint = DEFAULT_GLASS_TINT,
        buttonTint = DEFAULT_BUTTON_TINT,
        cornerScale = 1f,
    )

    val StandardDark: AppThemeDefinition = AppThemeDefinition(
        id = AppThemeId("standard-dark"),
        displayName = "Стандартная · тёмная",
        isDark = true,
        isBuiltIn = true,
        colors = AppThemePalette(
            backgroundTop = Color(0xFF111520),
            backgroundBottom = Color(0xFF05070D),
            backgroundGlow = Color(0xFF1B2A4A),
            surface = Color(0xFF1B1E27),
            surfaceVariant = Color(0xFF242936),
            onSurface = Color(0xFFF5F7FB),
            onSurfaceMuted = Color(0xFF9AA4B5),
            accent = Color(0xFF0A84FF),
            onAccent = Color(0xFFFFFFFF),
            accentSoft = Color(0xFF143052),
            outline = Color(0xFF3D4658),
            danger = Color(0xFFFF453A),
            onDanger = Color(0xFFFFFFFF),
            glassBase = Color(0xFF252B3A),
            glassBorder = Color(0xFF4B5B75),
            glassHighlight = Color(0xFFFFFFFF),
        ),
        glassTint = 0.52f,
        buttonTint = DEFAULT_BUTTON_TINT,
        cornerScale = 1f,
    )

    val builtIns: List<AppThemeDefinition> = listOf(StandardLight, StandardDark)
    val Default: AppThemeDefinition = StandardLight
    val DefaultId: AppThemeId = Default.id
}

/**
 * Снимок настроек тем оболочки.
 *
 * [themes] содержит встроенные и зарегистрированные пользовательские темы.
 * [glassTintOverride], [buttonTintOverride] и [accentOverride] — быстрые
 * пользовательские переопределения активной темы; `null` означает значение
 * из темы.
 * [fontFamilyOverride], [fontScaleOverride] и [backgroundOverrideId] — такие же
 * переопределения шрифта, его масштаба и фонового градиента. [fonts] —
 * каталог доступных шрифтов оболочки, включая зарегистрированные пользователем.
 */
@Immutable
data class AppThemeState(
    val themes: List<AppThemeDefinition> = AppThemePresets.builtIns,
    val fonts: List<AppFontChoice> = AppFonts.choices,
    val backgrounds: List<AppBackgroundOption> = AppThemeBackgrounds.choices,
    val selectedThemeId: AppThemeId = AppThemePresets.DefaultId,
    val glassTintOverride: Float? = null,
    val buttonTintOverride: Float? = null,
    val accentOverride: Color? = null,
    val fontFamilyOverride: AppFontId? = null,
    val fontScaleOverride: Float? = null,
    val backgroundOverrideId: AppBackgroundId? = null,
) {
    val selectedTheme: AppThemeDefinition
        get() = themes.firstOrNull { it.id == selectedThemeId } ?: AppThemePresets.Default

    val effectiveTheme: AppThemeDefinition
        get() {
            val base = selectedTheme
            val background = backgrounds.firstOrNull {
                it.id == backgroundOverrideId && it.isDark == base.isDark
            }
            val palette = background?.let {
                base.colors.copy(
                    backgroundTop = it.top,
                    backgroundBottom = it.bottom,
                    backgroundGlow = it.glow,
                )
            } ?: base.colors
            var effective = base.copy(
                colors = palette,
                glassTint = (glassTintOverride ?: base.glassTint).coerceIn(0f, 1f),
                buttonTint = (buttonTintOverride ?: base.buttonTint).coerceIn(0f, 1f),
                fontFamilyId = fontFamilyOverride ?: base.fontFamilyId,
                fontScale = (fontScaleOverride ?: base.fontScale).coerceIn(
                    AppThemeLimits.MIN_FONT_SCALE,
                    AppThemeLimits.MAX_FONT_SCALE,
                ),
            )
            accentOverride?.let { effective = effective.withAccent(it) }
            return effective
        }

    companion object {
        fun default(): AppThemeState = AppThemeState()
    }
}
