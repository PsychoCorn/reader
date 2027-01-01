package io.github.psychocorn.reader.design

import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Состояние тем оболочки на время жизни приложения.
 *
 * Контроллер уже поддерживает выбор встроенной или зарегистрированной
 * пользовательской темы, переопределения тонировки стекла и кнопок, акцента,
 * шрифта, масштаба типографики и фонового градиента, а также регистрацию
 * пользовательских шрифтов. Он намеренно не знает о БД/DataStore:
 * персистентность появится отдельным репозиторием на этапе хранения настроек,
 * а контроллер останется источником состояния UI. Значения сбрасываются при
 * холодном старте процесса.
 */
class AppThemeController(
    initialThemeId: AppThemeId = AppThemePresets.DefaultId,
    initialFonts: List<AppFontChoice> = AppFonts.choices,
) {
    private val lock = Any()
    private val builtInIds: Set<AppThemeId> = AppThemePresets.builtIns.mapTo(mutableSetOf()) { it.id }
    private var customThemes: List<AppThemeDefinition> = emptyList()
    private var fonts: List<AppFontChoice> = initialFonts.ifEmpty { AppFonts.choices }.distinctBy { it.id }
    private var selectedThemeId: AppThemeId =
        if (initialThemeId in builtInIds) initialThemeId else AppThemePresets.DefaultId
    private var glassTintOverride: Float? = null
    private var buttonTintOverride: Float? = null
    private var accentOverride: Color? = null
    private var fontFamilyOverride: AppFontId? = null
    private var fontScaleOverride: Float? = null
    private var backgroundOverrideId: AppBackgroundId? = null

    private val _state = MutableStateFlow(snapshot())
    val state: StateFlow<AppThemeState> = _state.asStateFlow()

    /**
     * Выбирает существующую тему. При смене темы быстрые переопределения
     * сбрасываются, чтобы тема открывалась в своём исходном оформлении.
     */
    fun selectTheme(id: AppThemeId): Boolean = synchronized(lock) {
        if (!exists(id)) return false
        if (selectedThemeId != id) {
            selectedThemeId = id
            clearOverrides()
            publish()
        }
        true
    }

    /**
     * Регистрирует пользовательскую тему и сразу выбирает её. Повторная
     * регистрация с тем же id заменяет прежнюю пользовательскую тему.
     * Встроенные id зарезервированы: попытка их переопределить возвращает false.
     */
    fun registerCustomTheme(theme: AppThemeDefinition): Boolean = synchronized(lock) {
        if (theme.isBuiltIn || theme.id in builtInIds) return false
        val normalized = theme.copy(isBuiltIn = false)
        customThemes = customThemes.filterNot { it.id == normalized.id } + normalized
        selectedThemeId = normalized.id
        clearOverrides()
        publish()
        true
    }

    /** Удаляет только пользовательскую тему; встроенные темы не удаляются. */
    fun removeCustomTheme(id: AppThemeId): Boolean = synchronized(lock) {
        if (id in builtInIds || customThemes.none { it.id == id }) return false
        customThemes = customThemes.filterNot { it.id == id }
        if (selectedThemeId == id) {
            selectedThemeId = AppThemePresets.DefaultId
            clearOverrides()
        }
        publish()
        true
    }

    /** Задаёт тонировку стекла поверх активной темы; `null` возвращает значение темы. */
    fun setGlassTint(value: Float?) = synchronized(lock) {
        if (value == null) {
            glassTintOverride = null
        } else {
            require(value.isFinite()) { "Тонировка стекла должна быть конечным числом" }
            glassTintOverride = value.coerceIn(0f, 1f)
        }
        publish()
    }

    /** Задаёт тонировку кнопок поверх активной темы; `null` возвращает значение темы. */
    fun setButtonTint(value: Float?) = synchronized(lock) {
        if (value == null) {
            buttonTintOverride = null
        } else {
            require(value.isFinite()) { "Тонировка кнопок должна быть конечным числом" }
            buttonTintOverride = value.coerceIn(0f, 1f)
        }
        publish()
    }

    /** Задаёт быстрый акцент поверх активной темы; `null` возвращает акцент темы. */
    fun setAccent(color: Color?) = synchronized(lock) {
        accentOverride = color
        publish()
    }

    /**
     * Выбирает шрифт оболочки из каталога [AppThemeState.fonts]; `null`
     * возвращает шрифт активной темы. Неизвестный id отвергается без изменения.
     */
    fun setFontFamily(id: AppFontId?): Boolean = synchronized(lock) {
        if (id == null) {
            fontFamilyOverride = null
        } else {
            if (fonts.none { it.id == id }) return false
            fontFamilyOverride = id
        }
        publish()
        true
    }

    /** Масштабирует типографику оболочки; `null` возвращает значение темы. */
    fun setFontScale(value: Float?) = synchronized(lock) {
        if (value == null) {
            fontScaleOverride = null
        } else {
            require(value.isFinite()) { "Масштаб шрифта должен быть конечным числом" }
            fontScaleOverride = value.coerceIn(
                AppThemeLimits.MIN_FONT_SCALE,
                AppThemeLimits.MAX_FONT_SCALE,
            )
        }
        publish()
    }

    /** Возвращает шрифт и его масштаб к значениям активной темы. */
    fun resetTypographyOverrides() = synchronized(lock) {
        fontFamilyOverride = null
        fontScaleOverride = null
        publish()
    }

    /**
     * Выбирает фоновый градиент, совместимый по светлоте с активной темой;
     * `null` возвращает фон темы. Несовместимый вариант отвергается.
     */
    fun setBackground(id: AppBackgroundId?): Boolean = synchronized(lock) {
        if (id == null) {
            backgroundOverrideId = null
        } else {
            val background = AppThemeBackgrounds.choices.firstOrNull { it.id == id } ?: return false
            if (background.isDark != currentThemeIsDark()) return false
            backgroundOverrideId = id
        }
        publish()
        true
    }

    fun resetBackgroundOverride() = synchronized(lock) {
        backgroundOverrideId = null
        publish()
    }

    /**
     * Регистрирует пользовательский шрифт для будущего импорта TTF/ресурсов.
     * Встроенные id не переопределяются; пользовательский id можно заменить.
     */
    fun registerFont(font: AppFontChoice): Boolean = synchronized(lock) {
        if (font.id in AppFonts.builtInIds) return false
        fonts = fonts.filterNot { it.id == font.id } + font
        publish()
        true
    }

    /** Сбрасывает переопределения и возвращает встроенную тему по умолчанию. */
    fun resetToDefault() = synchronized(lock) {
        selectedThemeId = AppThemePresets.DefaultId
        clearOverrides()
        publish()
    }

    private fun currentThemeIsDark(): Boolean =
        (AppThemePresets.builtIns + customThemes).firstOrNull { it.id == selectedThemeId }?.isDark
            ?: AppThemePresets.Default.isDark

    private fun clearOverrides() {
        glassTintOverride = null
        buttonTintOverride = null
        accentOverride = null
        fontFamilyOverride = null
        fontScaleOverride = null
        backgroundOverrideId = null
    }

    private fun exists(id: AppThemeId): Boolean =
        id in builtInIds || customThemes.any { it.id == id }

    private fun snapshot(): AppThemeState = AppThemeState(
        themes = AppThemePresets.builtIns + customThemes,
        fonts = fonts,
        backgrounds = AppThemeBackgrounds.choices,
        selectedThemeId = selectedThemeId,
        glassTintOverride = glassTintOverride,
        buttonTintOverride = buttonTintOverride,
        accentOverride = accentOverride,
        fontFamilyOverride = fontFamilyOverride,
        fontScaleOverride = fontScaleOverride,
        backgroundOverrideId = backgroundOverrideId,
    )

    private fun publish() {
        _state.value = snapshot()
    }
}
