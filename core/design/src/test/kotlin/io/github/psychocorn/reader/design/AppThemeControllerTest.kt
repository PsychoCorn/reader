package io.github.psychocorn.reader.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AppThemeControllerTest {
    @Test
    fun defaultThemeIsStandardLightWithBalancedGlass() {
        val state = AppThemeController().state.value

        assertEquals(AppThemePresets.StandardLight.id, state.selectedThemeId)
        assertEquals("Стандартная", state.effectiveTheme.displayName)
        assertFalse(state.effectiveTheme.isDark)
        assertEquals(AppThemePresets.DEFAULT_GLASS_TINT, state.effectiveTheme.glassTint)
        assertEquals(AppThemePresets.DEFAULT_BUTTON_TINT, state.effectiveTheme.buttonTint)
        assertEquals(AppThemePresets.builtIns, state.themes)
        assertEquals(AppFonts.choices, state.fonts)
        assertEquals(AppThemeBackgrounds.Mist.top, state.effectiveTheme.colors.backgroundTop)
        assertEquals(AppThemeBackgrounds.Mist.bottom, state.effectiveTheme.colors.backgroundBottom)
        assertNull(state.glassTintOverride)
        assertNull(state.buttonTintOverride)
        assertNull(state.accentOverride)
        assertNull(state.fontFamilyOverride)
        assertNull(state.fontScaleOverride)
        assertNull(state.backgroundOverrideId)
    }

    @Test
    fun selectThemeSwitchesBuiltInAndRejectsUnknown() {
        val controller = AppThemeController()
        controller.setGlassTint(0.9f)
        controller.setButtonTint(0.2f)
        controller.setFontScale(1.2f)

        assertTrue(controller.selectTheme(AppThemePresets.StandardDark.id))
        val dark = controller.state.value
        assertEquals(AppThemePresets.StandardDark.id, dark.selectedThemeId)
        assertTrue(dark.effectiveTheme.isDark)
        assertEquals(AppThemePresets.StandardDark.glassTint, dark.effectiveTheme.glassTint)
        assertEquals(AppThemePresets.StandardDark.buttonTint, dark.effectiveTheme.buttonTint)
        assertNull("Смена темы сбрасывает быстрые переопределения", dark.glassTintOverride)
        assertNull(dark.buttonTintOverride)
        assertNull(dark.fontScaleOverride)

        assertFalse(controller.selectTheme(AppThemeId("missing")))
        assertEquals(AppThemePresets.StandardDark.id, controller.state.value.selectedThemeId)
    }

    @Test
    fun glassTintOverrideClampsAndCanBeReset() {
        val controller = AppThemeController()

        controller.setGlassTint(0.8f)
        assertEquals(0.8f, controller.state.value.effectiveTheme.glassTint)
        assertEquals(0.8f, controller.state.value.glassTintOverride)

        controller.setGlassTint(2f)
        assertEquals(1f, controller.state.value.effectiveTheme.glassTint)
        controller.setGlassTint(-1f)
        assertEquals(0f, controller.state.value.effectiveTheme.glassTint)
        assertEquals(
            "0 — максимально прозрачное стекло",
            0.46f,
            controller.state.value.effectiveTheme.glassColors().fillTop.alpha,
            0.003f,
        )
        controller.setGlassTint(1f)
        assertEquals(
            "1 — полностью тонированное стекло",
            0.88f,
            controller.state.value.effectiveTheme.glassColors().fillTop.alpha,
            0.003f,
        )

        controller.setGlassTint(null)
        assertNull(controller.state.value.glassTintOverride)
        assertEquals(AppThemePresets.StandardLight.glassTint, controller.state.value.effectiveTheme.glassTint)
        assertThrows(IllegalArgumentException::class.java) { controller.setGlassTint(Float.NaN) }
    }

    @Test
    fun buttonTintIsIndependentOfGlassAndCanBeReset() {
        val controller = AppThemeController()

        assertEquals(AppThemePresets.DEFAULT_BUTTON_TINT, controller.state.value.effectiveTheme.buttonTint)
        assertEquals(
            "По умолчанию фон кнопок почти непрозрачный",
            0.9025f,
            controller.state.value.effectiveTheme.buttonFillColor().alpha,
            0.003f,
        )

        controller.setButtonTint(0.95f)
        val tinted = controller.state.value
        assertEquals(0.95f, tinted.effectiveTheme.buttonTint)
        assertEquals(0.95f, tinted.buttonTintOverride)
        assertEquals("Тонировка стекла не меняется вместе с кнопками", AppThemePresets.DEFAULT_GLASS_TINT, tinted.effectiveTheme.glassTint)
        assertNull(tinted.glassTintOverride)

        controller.setGlassTint(0.2f)
        assertEquals(0.95f, controller.state.value.effectiveTheme.buttonTint)
        assertEquals(0.2f, controller.state.value.glassTintOverride)

        controller.setButtonTint(2f)
        assertEquals(1f, controller.state.value.effectiveTheme.buttonTint)
        assertEquals(1f, controller.state.value.effectiveTheme.buttonFillColor().alpha)
        controller.setButtonTint(-1f)
        assertEquals(0f, controller.state.value.effectiveTheme.buttonTint)
        assertEquals(0.35f, controller.state.value.effectiveTheme.buttonFillColor().alpha, 0.003f)
        controller.setButtonTint(0.7f)
        assertEquals(0.805f, controller.state.value.effectiveTheme.buttonFillColor().alpha, 0.003f)

        controller.setButtonTint(null)
        assertNull(controller.state.value.buttonTintOverride)
        assertEquals(AppThemePresets.StandardLight.buttonTint, controller.state.value.effectiveTheme.buttonTint)
        assertThrows(IllegalArgumentException::class.java) { controller.setButtonTint(Float.NaN) }
    }

    @Test
    fun accentOverrideComputesContrastingForegroundAndCanBeReset() {
        val controller = AppThemeController()
        val yellow = Color(0xFFFFCC00)

        controller.setAccent(yellow)
        val yellowTheme = controller.state.value.effectiveTheme
        assertEquals(yellow, yellowTheme.colors.accent)
        assertTrue("На светлом акценте текст должен быть тёмным", yellowTheme.colors.onAccent.luminance() < 0.5f)
        assertNotEquals(AppThemePresets.StandardLight.colors.accentSoft, yellowTheme.colors.accentSoft)

        val darkBlue = Color(0xFF003A80)
        controller.setAccent(darkBlue)
        assertEquals(Color.White, controller.state.value.effectiveTheme.colors.onAccent)

        controller.setAccent(null)
        assertNull(controller.state.value.accentOverride)
        assertEquals(AppThemePresets.StandardLight.colors.accent, controller.state.value.effectiveTheme.colors.accent)
    }

    @Test
    fun fontFamilyAndScaleOverridesAreIndependentOfDocumentTheme() {
        val controller = AppThemeController()

        assertTrue(controller.setFontFamily(AppFonts.Serif.id))
        assertEquals(AppFonts.Serif.id, controller.state.value.effectiveTheme.fontFamilyId)
        assertFalse(controller.setFontFamily(AppFontId("not-registered")))
        assertEquals(AppFonts.Serif.id, controller.state.value.fontFamilyOverride)

        controller.setFontScale(1.2f)
        assertEquals(1.2f, controller.state.value.effectiveTheme.fontScale)
        controller.setFontScale(9f)
        assertEquals(AppThemeLimits.MAX_FONT_SCALE, controller.state.value.effectiveTheme.fontScale)
        controller.setFontScale(0.01f)
        assertEquals(AppThemeLimits.MIN_FONT_SCALE, controller.state.value.effectiveTheme.fontScale)

        controller.resetTypographyOverrides()
        assertNull(controller.state.value.fontFamilyOverride)
        assertNull(controller.state.value.fontScaleOverride)
        assertEquals(AppFonts.DefaultId, controller.state.value.effectiveTheme.fontFamilyId)
        assertEquals(1f, controller.state.value.effectiveTheme.fontScale)
        assertThrows(IllegalArgumentException::class.java) { controller.setFontScale(Float.NaN) }
    }

    @Test
    fun customFontCanBeRegisteredAndSelected() {
        val controller = AppThemeController()
        val customFont = AppFontChoice(
            id = AppFontId("user-literary"),
            displayName = "Пользовательский литературный",
            family = androidx.compose.ui.text.font.FontFamily.Serif,
        )

        assertTrue(controller.registerFont(customFont))
        assertTrue(customFont in controller.state.value.fonts)
        assertTrue(controller.setFontFamily(customFont.id))
        assertEquals(customFont.id, controller.state.value.effectiveTheme.fontFamilyId)
        assertFalse("Встроенный шрифт нельзя заменить", controller.registerFont(AppFonts.System))
    }

    @Test
    fun backgroundOverrideMustMatchThemePolarityAndIsClearedOnThemeChange() {
        val controller = AppThemeController()

        assertTrue(controller.setBackground(AppThemeBackgrounds.WarmPaper.id))
        assertEquals(AppThemeBackgrounds.WarmPaper.top, controller.state.value.effectiveTheme.colors.backgroundTop)
        assertEquals(AppThemeBackgrounds.WarmPaper.bottom, controller.state.value.effectiveTheme.colors.backgroundBottom)
        assertFalse(
            "Тёмный фон не применяется к светлой теме",
            controller.setBackground(AppThemeBackgrounds.Night.id),
        )
        assertEquals(AppThemeBackgrounds.WarmPaper.id, controller.state.value.backgroundOverrideId)

        controller.selectTheme(AppThemePresets.StandardDark.id)
        assertNull(controller.state.value.backgroundOverrideId)
        assertEquals(AppThemeBackgrounds.Night.top, controller.state.value.effectiveTheme.colors.backgroundTop)
        assertTrue(controller.setBackground(AppThemeBackgrounds.Aurora.id))
        assertEquals(AppThemeBackgrounds.Aurora.top, controller.state.value.effectiveTheme.colors.backgroundTop)

        controller.setBackground(null)
        assertNull(controller.state.value.backgroundOverrideId)
        assertEquals(AppThemeBackgrounds.Night.top, controller.state.value.effectiveTheme.colors.backgroundTop)
    }

    @Test
    fun customThemeCanBeRegisteredReplacedSelectedAndRemoved() {
        val controller = AppThemeController()
        val custom = AppThemePresets.Default.copy(
            id = AppThemeId("user-warm"),
            displayName = "Тёплая бумага",
            isBuiltIn = false,
            glassTint = 0.7f,
            buttonTint = 0.6f,
            fontFamilyId = AppFonts.Serif.id,
            fontScale = 1.1f,
            colors = AppThemePresets.Default.colors.copy(
                surface = Color(0xFFFFFBF2),
                backgroundTop = Color(0xFFFCF8F2),
                backgroundBottom = Color(0xFFF1E6D4),
            ),
        )
        controller.setGlassTint(0.1f)
        controller.setFontScale(0.9f)

        assertTrue(controller.registerCustomTheme(custom))
        val state = controller.state.value
        assertEquals(custom.id, state.selectedThemeId)
        assertEquals(3, state.themes.size)
        assertEquals(custom.id, state.effectiveTheme.id)
        assertEquals("Пользовательская тема выбирается со своими значениями", 0.7f, state.effectiveTheme.glassTint)
        assertEquals(0.6f, state.effectiveTheme.buttonTint)
        assertEquals(AppFonts.Serif.id, state.effectiveTheme.fontFamilyId)
        assertEquals(1.1f, state.effectiveTheme.fontScale)
        assertNull(state.glassTintOverride)
        assertNull(state.buttonTintOverride)
        assertNull(state.fontScaleOverride)

        val replacement = custom.copy(displayName = "Тёплая бумага 2", glassTint = 0.6f)
        assertTrue(controller.registerCustomTheme(replacement))
        assertEquals(3, controller.state.value.themes.size)
        assertEquals("Тёплая бумага 2", controller.state.value.effectiveTheme.displayName)

        assertFalse(
            "Встроенный id зарезервирован",
            controller.registerCustomTheme(AppThemePresets.StandardLight.copy(displayName = "Подмена", isBuiltIn = false)),
        )
        assertFalse(controller.removeCustomTheme(AppThemePresets.StandardLight.id))
        assertTrue(controller.removeCustomTheme(custom.id))
        assertEquals(2, controller.state.value.themes.size)
        assertEquals("Удаление активной темы возвращает стандартную тему", AppThemePresets.DefaultId, controller.state.value.selectedThemeId)
        assertFalse(controller.removeCustomTheme(custom.id))
    }

    @Test
    fun removingInactiveCustomThemeKeepsCurrentSelection() {
        val controller = AppThemeController()
        val custom = AppThemePresets.Default.copy(
            id = AppThemeId("inactive"),
            displayName = "Неактивная",
            isBuiltIn = false,
        )
        assertTrue(controller.registerCustomTheme(custom))
        assertTrue(controller.selectTheme(AppThemePresets.StandardDark.id))

        assertTrue(controller.removeCustomTheme(custom.id))
        assertEquals(AppThemePresets.StandardDark.id, controller.state.value.selectedThemeId)
    }

    @Test
    fun resetToDefaultClearsAllOverridesButKeepsRegisteredThemesAndFonts() {
        val controller = AppThemeController()
        val customFont = AppFontChoice(AppFontId("custom-font"), "Свой", androidx.compose.ui.text.font.FontFamily.SansSerif)
        controller.registerFont(customFont)
        val custom = AppThemePresets.Default.copy(
            id = AppThemeId("custom-theme"),
            displayName = "Своя",
            isBuiltIn = false,
        )
        controller.registerCustomTheme(custom)
        controller.setGlassTint(0.8f)
        controller.setButtonTint(0.4f)
        controller.setAccent(Color(0xFFFF9500))
        controller.setFontFamily(customFont.id)
        controller.setFontScale(1.2f)
        controller.setBackground(AppThemeBackgrounds.Mint.id)

        controller.resetToDefault()

        val state = controller.state.value
        assertEquals(AppThemePresets.DefaultId, state.selectedThemeId)
        assertEquals(AppThemePresets.StandardLight, state.effectiveTheme)
        assertNull(state.glassTintOverride)
        assertNull(state.buttonTintOverride)
        assertNull(state.accentOverride)
        assertNull(state.fontFamilyOverride)
        assertNull(state.fontScaleOverride)
        assertNull(state.backgroundOverrideId)
        assertTrue(state.themes.any { it.id == custom.id })
        assertTrue(state.fonts.any { it.id == customFont.id })
    }

    @Test
    fun stateOverridesAreAppliedToEffectiveThemeWithoutMutatingPreset() {
        val state = AppThemeState.default().copy(
            glassTintOverride = 0.9f,
            buttonTintOverride = 0.35f,
            accentOverride = Color(0xFFFF2D55),
            fontFamilyOverride = AppFonts.Monospace.id,
            fontScaleOverride = 1.15f,
            backgroundOverrideId = AppThemeBackgrounds.WarmPaper.id,
        )

        val effective = state.effectiveTheme
        assertEquals(0.9f, effective.glassTint)
        assertEquals(0.35f, effective.buttonTint)
        assertEquals(0.5775f, effective.buttonFillColor().alpha, 0.003f)
        assertEquals(Color(0xFFFF2D55), effective.colors.accent)
        assertEquals(AppFonts.Monospace.id, effective.fontFamilyId)
        assertEquals(1.15f, effective.fontScale)
        assertEquals(AppThemeBackgrounds.WarmPaper.top, effective.colors.backgroundTop)
        assertEquals("Встроенный пресет не мутируется", 0.45f, AppThemePresets.StandardLight.glassTint)
        assertEquals(AppThemePresets.DEFAULT_BUTTON_TINT, AppThemePresets.StandardLight.buttonTint)
        assertEquals(Color(0xFF007AFF), AppThemePresets.StandardLight.colors.accent)
    }

    @Test
    fun invalidThemeDefinitionsAreRejectedAtConstruction() {
        assertThrows(IllegalArgumentException::class.java) {
            AppThemePresets.Default.copy(displayName = " ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AppThemePresets.Default.copy(glassTint = 1.5f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AppThemePresets.Default.copy(buttonTint = 1.5f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AppThemePresets.Default.copy(cornerScale = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AppThemePresets.Default.copy(fontScale = 2f)
        }
    }

}
