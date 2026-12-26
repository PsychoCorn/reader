package io.github.psychocorn.reader.feature.reader

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.psychocorn.reader.design.AppFonts
import io.github.psychocorn.reader.design.AppThemeAccents
import io.github.psychocorn.reader.design.AppThemeBackgrounds
import io.github.psychocorn.reader.design.AppThemeController
import io.github.psychocorn.reader.design.AppThemePresets
import io.github.psychocorn.reader.design.AppThemeState
import io.github.psychocorn.reader.design.ReaderDesignTheme
import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.LayoutKind
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.NavigationMode
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReaderTheme
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.RenderedDocument
import io.github.psychocorn.reader.rendering.api.model.RenderCapabilities
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.model.TocEntry
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import io.github.psychocorn.reader.rendering.api.session.RenderState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * Runtime-проверка Compose-оболочки без устройства: действия на экране
 * определяются только capabilities/state, а клики доходят до колбэков.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
@Suppress("DEPRECATION")
class ReaderChromeRobolectricTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun flowCapabilitiesShowTocStepsSettingsAndHidePageJump() {
        val documentId = DocumentId("chrome-flow")
        val tocTarget = Locator(
            documentId,
            PositionAnchor.Flow("fake-flow-1", "section-2", "position-2"),
        )
        val capabilities = RenderCapabilities(
            layout = LayoutKind.FLOW,
            navigation = setOf(NavigationMode.PAGINATED, NavigationMode.INTERNAL_LINKS),
            toc = true,
            selection = true,
            search = true,
            zoom = setOf(ZoomMode.TEXT_SIZE),
            appearance = setOf(AppearanceOption.THEME),
            pageJump = false,
            stepNavigation = true,
        )
        val document = RenderedDocument(
            descriptor = DocumentDescriptor(documentId, "chrome.fake", DocumentFormat.TXT, 10),
            title = "Книга для проверки оболочки",
            authors = listOf("Автор"),
            capabilities = capabilities,
            toc = listOf(TocEntry("toc-0", "Глава 1", tocTarget)),
        )
        val renderState = RenderState(
            phase = RenderState.Phase.READY,
            progress = ReadingProgress.Fraction(0.5),
            canGoForward = true,
            canGoBackward = false,
            preferences = RenderPreferences(),
        )
        val ready = ReaderUiState.Ready(
            document = document,
            title = document.title!!,
            locator = Locator(documentId, PositionAnchor.Flow("fake-flow-1", null, "position-1"), 0.5),
            progress = renderState.progress,
            preferences = renderState.preferences,
            actions = ReaderActions.from(document, renderState),
        )
        var selectedLocator: Locator? = null
        var selectedTheme: ReaderTheme? = null
        var selectedScale: Float? = null

        compose.setContent {
            MaterialTheme {
                ReaderChrome(
                    state = ready,
                    callbacks = ReaderChromeCallbacks(
                        onGoTo = { selectedLocator = it },
                        onThemeSelected = { selectedTheme = it },
                        onTextScaleChange = { selectedScale = it },
                    ),
                )
            }
        }

        compose.onNodeWithText("Книга для проверки оболочки").assertIsDisplayed()
        compose.onNodeWithText("Прочитано 50%").assertIsDisplayed()
        compose.onNodeWithText("Оглавление").assertIsDisplayed()
        compose.onNodeWithText("Настройки").assertIsDisplayed()
        compose.onNodeWithText("Вперёд").assertIsEnabled()
        compose.onNodeWithText("Назад").assertIsNotEnabled()
        compose.onNodeWithText("Перейти").assertDoesNotExist()
        compose.onNodeWithText("Страница").assertDoesNotExist()

        compose.onNodeWithText("Оглавление").performClick()
        compose.onNodeWithText("Глава 1").assertIsDisplayed().performClick()
        assertEquals(tocTarget, selectedLocator)

        compose.onNodeWithText("Настройки").performClick()
        compose.onNodeWithText("Тёмная").assertIsDisplayed().performClick()
        compose.onNodeWithText("A+").assertIsDisplayed().performClick()
        assertEquals(ReaderTheme.DARK, selectedTheme)
        assertEquals(1.1f, selectedScale ?: 0f, 0.0001f)
    }

    @Test
    fun pagedCapabilitiesShowPageJumpOnlyAndForwardPageCallback() {
        val documentId = DocumentId("chrome-pages")
        val capabilities = RenderCapabilities(
            layout = LayoutKind.FIXED_PAGES,
            navigation = setOf(NavigationMode.SCROLL, NavigationMode.INTERNAL_LINKS),
            toc = false,
            selection = true,
            search = true,
            zoom = setOf(ZoomMode.PINCH),
            appearance = emptySet(),
            pageJump = true,
            stepNavigation = false,
        )
        val document = RenderedDocument(
            descriptor = DocumentDescriptor(documentId, "pages.fake", DocumentFormat.TXT, 10),
            title = "Постраничный фейк",
            authors = emptyList(),
            capabilities = capabilities,
            toc = emptyList(),
        )
        val renderState = RenderState(
            phase = RenderState.Phase.READY,
            progress = ReadingProgress.Pages(current = 2, total = 5),
        )
        val ready = ReaderUiState.Ready(
            document = document,
            title = document.title!!,
            locator = Locator(documentId, PositionAnchor.Page(1), 0.25),
            progress = renderState.progress,
            preferences = RenderPreferences(),
            actions = ReaderActions.from(document, renderState),
        )
        var requestedPage: Int? = null

        compose.setContent {
            MaterialTheme {
                ReaderChrome(
                    state = ready,
                    callbacks = ReaderChromeCallbacks(onJumpToPage = { requestedPage = it }),
                )
            }
        }

        compose.onNodeWithText("Страница 2 из 5").assertIsDisplayed()
        compose.onNodeWithText("Перейти").assertIsNotEnabled()
        compose.onNodeWithText("Оглавление").assertDoesNotExist()
        compose.onNodeWithText("Настройки").assertDoesNotExist()
        compose.onNodeWithText("Вперёд").assertDoesNotExist()
        compose.onNodeWithText("Назад").assertDoesNotExist()

        compose.onNode(hasSetTextAction()).performTextInput("4")
        compose.onNodeWithText("Перейти").assertIsEnabled().performClick()
        assertEquals(4, requestedPage)
    }

    @Test
    fun designDialogChangesThemeGlassAccentFontScaleBackgroundAndResets() {
        val controller = AppThemeController()
        var designState by mutableStateOf(controller.state.value)
        var selectedAutoHide by mutableStateOf(ReaderMenuSettings.DEFAULT_AUTO_HIDE_MILLIS)
        fun sync() {
            designState = controller.state.value
        }

        compose.setContent {
            ReaderChrome(
                state = ReaderUiState.Idle,
                themeState = designState,
                menuAutoHideMillis = selectedAutoHide,
                callbacks = ReaderChromeCallbacks(
                    onAppThemeSelected = { id ->
                        controller.selectTheme(id)
                        sync()
                    },
                    onGlassTintChanged = { value ->
                        controller.setGlassTint(value)
                        sync()
                    },
                    onAccentChanged = { color ->
                        controller.setAccent(color)
                        sync()
                    },
                    onFontFamilySelected = { id ->
                        controller.setFontFamily(id)
                        sync()
                    },
                    onFontScaleChanged = { scale ->
                        controller.setFontScale(scale)
                        sync()
                    },
                    onResetTypography = {
                        controller.resetTypographyOverrides()
                        sync()
                    },
                    onBackgroundSelected = { id ->
                        controller.setBackground(id)
                        sync()
                    },
                    onResetDesign = {
                        controller.resetToDefault()
                        sync()
                    },
                    onMenuAutoHideChanged = { millis -> selectedAutoHide = millis },
                ),
            )
        }

        compose.onNodeWithText("Оформление").assertIsDisplayed().performClick()
        compose.onNodeWithText("Тема приложения").assertIsDisplayed()
        compose.onNodeWithText("Стекло: 45% тонировки").assertIsDisplayed()

        compose.onNodeWithText("Стандартная · тёмная").assertIsDisplayed().performClick()
        assertEquals(AppThemePresets.StandardDark.id, designState.selectedThemeId)
        compose.onNodeWithText("Стекло: 52% тонировки").assertIsDisplayed()

        compose.onNodeWithContentDescription("Тонировка стекла")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { setProgress ->
                assertTrue("Slider должен принять новое значение", setProgress(0.7f))
            }
        val glassOverride = designState.glassTintOverride
        assertTrue("Тонировка должна измениться через Slider", glassOverride != null && abs(glassOverride - 0.7f) <= 0.051f)

        compose.onNodeWithText("Розовый").performScrollTo().assertIsDisplayed().performClick()
        val pink = AppThemeAccents.options.first { it.id == "pink" }.color
        assertEquals(pink, designState.accentOverride)

        compose.onNodeWithText("С засечками").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(AppFonts.Serif.id, designState.fontFamilyOverride)

        compose.onNodeWithContentDescription("Масштаб шрифта")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { setProgress ->
                assertTrue("Slider должен принять новый масштаб", setProgress(1.1f))
            }
        val scaleOverride = designState.fontScaleOverride
        assertTrue("Масштаб шрифта должен измениться через Slider", scaleOverride != null && scaleOverride in 1.049f..1.151f)

        compose.onNodeWithText("Аврора").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(AppThemeBackgrounds.Aurora.id, designState.backgroundOverrideId)
        assertEquals(AppThemeBackgrounds.Aurora.top, designState.effectiveTheme.colors.backgroundTop)

        compose.onNodeWithText("5 секунд").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(5_000L, selectedAutoHide)

        compose.onNodeWithText("Сбросить оформление").performScrollTo().performClick()
        assertEquals(AppThemePresets.DefaultId, designState.selectedThemeId)
        assertEquals(AppThemePresets.StandardLight, designState.effectiveTheme)
        assertNull(designState.glassTintOverride)
        assertNull(designState.accentOverride)
        assertNull(designState.fontFamilyOverride)
        assertNull(designState.fontScaleOverride)
        assertNull(designState.backgroundOverrideId)
        assertEquals("Сброс оформления не меняет автоскрытие меню", 5_000L, selectedAutoHide)
        compose.onNodeWithText("Готово").performClick()
        compose.onNodeWithText("Оформление").assertIsDisplayed()
    }

    @Test
    fun menuCornerButtonTogglesPanelWithAnimationAndOutsideTapRequestsHide() {
        var expanded by mutableStateOf(true)
        var outsideTaps = 0
        var interactions = 0

        compose.setContent {
            ReaderChrome(
                state = ReaderUiState.Idle,
                menuExpanded = expanded,
                callbacks = ReaderChromeCallbacks(
                    onOpenDemo = {},
                    onMenuToggle = { expanded = !expanded },
                    onMenuOutsideTap = {
                        outsideTaps += 1
                        expanded = false
                    },
                    onMenuInteraction = { interactions += 1 },
                ),
            )
        }

        compose.onNodeWithText("Оформление").assertIsDisplayed()
        compose.onNodeWithContentDescription("Свернуть меню").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertFalse("Круглая кнопка должна сворачивать меню", expanded)
        compose.onNodeWithText("Оформление").assertDoesNotExist()

        compose.onNodeWithContentDescription("Открыть меню").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertTrue("Та же кнопка должна раскрывать меню", expanded)
        compose.onNodeWithText("Оформление").assertIsDisplayed()

        val interactionsBeforeOutsideTap = interactions
        compose.onRoot().performTouchInput {
            click(Offset(width / 2f, height - 10f))
        }
        compose.waitForIdle()
        assertEquals(1, outsideTaps)
        assertFalse("Касание вне панели скрывает меню сразу", expanded)

        compose.onNodeWithContentDescription("Открыть меню").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Оформление").performClick()
        assertTrue(
            "Нажатие на действие меню должно отмечаться как взаимодействие",
            interactions > interactionsBeforeOutsideTap,
        )
        assertEquals("Клик внутри панели не должен срабатывать как клик снаружи", 1, outsideTaps)
        assertTrue("Клик внутри панели не должен сворачивать меню", expanded)
    }

    @Test
    fun darkThemeProvidesLightDefaultTextColorForBareText() {
        val controller = AppThemeController()
        controller.selectTheme(AppThemePresets.StandardDark.id)
        var capturedContentColor: Color? = null

        compose.setContent {
            ReaderDesignTheme(themeState = controller.state.value) {
                capturedContentColor = LocalContentColor.current
                Text("reader")
                Text("Прочитано 0%")
            }
        }

        compose.waitForIdle()
        assertEquals(
            "Text без явного цвета в тёмной теме должен получать светлый onSurface",
            Color(0xFFF5F7FB),
            capturedContentColor,
        )
    }
}
