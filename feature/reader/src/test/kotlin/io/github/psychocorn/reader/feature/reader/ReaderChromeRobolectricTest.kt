package io.github.psychocorn.reader.feature.reader

import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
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
import io.github.psychocorn.reader.rendering.api.registry.RendererRegistry
import io.github.psychocorn.reader.rendering.api.session.RenderState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit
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
        compose.onNodeWithContentDescription("Вперёд").assertIsEnabled()
        compose.onNodeWithContentDescription("Назад").assertIsNotEnabled()
        compose.onNodeWithText(">").assertIsDisplayed()
        compose.onNodeWithText("<").assertIsDisplayed()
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
        compose.onNodeWithContentDescription("Вперёд").assertDoesNotExist()
        compose.onNodeWithContentDescription("Назад").assertDoesNotExist()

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
                    onButtonTintChanged = { value ->
                        controller.setButtonTint(value)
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
        compose.onNodeWithText("Стекло меню: 45% тонировки").assertIsDisplayed()
        compose.onNodeWithText("Кнопки меню: 85% тонировки").assertIsDisplayed()

        compose.onNodeWithText("Стандартная · тёмная").assertIsDisplayed().performClick()
        assertEquals(AppThemePresets.StandardDark.id, designState.selectedThemeId)
        compose.onNodeWithText("Стекло меню: 52% тонировки").assertIsDisplayed()
        compose.onNodeWithText("Кнопки меню: 85% тонировки").assertIsDisplayed()

        compose.onNodeWithContentDescription("Тонировка стекла")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { setProgress ->
                assertTrue("Slider должен принять новое значение", setProgress(0.7f))
            }
        val glassOverride = designState.glassTintOverride
        assertTrue("Тонировка должна измениться через Slider", glassOverride != null && abs(glassOverride - 0.7f) <= 0.051f)

        compose.onNodeWithContentDescription("Тонировка кнопок")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { setProgress ->
                assertTrue("Slider кнопок должен принять новое значение", setProgress(0.95f))
            }
        val buttonOverride = designState.buttonTintOverride
        assertTrue("Тонировка кнопок должна измениться через отдельный Slider", buttonOverride != null && buttonOverride in 0.899f..1f)
        assertEquals("Тонировка кнопок не меняет тонировку стекла", glassOverride, designState.glassTintOverride)

        compose.onNodeWithText("Вернуть кнопки темы").performScrollTo().assertIsDisplayed().performClick()
        assertNull(designState.buttonTintOverride)
        compose.onNodeWithText("Кнопки меню: 85% тонировки").performScrollTo().assertIsDisplayed()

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
        assertNull(designState.buttonTintOverride)
        assertNull(designState.accentOverride)
        assertNull(designState.fontFamilyOverride)
        assertNull(designState.fontScaleOverride)
        assertNull(designState.backgroundOverrideId)
        assertEquals("Сброс оформления не меняет автоскрытие меню", 5_000L, selectedAutoHide)
        compose.onNodeWithText("Готово").performClick()
        compose.onNodeWithText("Оформление").assertIsDisplayed()
    }

    @Test
    fun menuButtonAppearsOnlyWhenCollapsedAndOutsideTapHidesPanel() {
        var expanded by mutableStateOf(true)
        var outsideTaps = 0
        var interactions = 0

        compose.setContent {
            ReaderChrome(
                state = ReaderUiState.Idle,
                menuExpanded = expanded,
                callbacks = ReaderChromeCallbacks(
                    onOpenDocument = {},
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
        compose.onNodeWithContentDescription("Открыть меню").assertDoesNotExist()
        compose.onNodeWithContentDescription("Свернуть меню").assertDoesNotExist()

        compose.onRoot().performTouchInput {
            click(Offset(width / 2f, height - 10f))
        }
        compose.waitForIdle()
        assertEquals(1, outsideTaps)
        assertFalse("Касание вне панели скрывает меню сразу", expanded)
        compose.onNodeWithText("Оформление").assertDoesNotExist()
        compose.onNodeWithContentDescription("Открыть меню").assertIsDisplayed()

        compose.onNodeWithContentDescription("Открыть меню").performClick()
        compose.waitForIdle()
        assertTrue("Круглая кнопка должна раскрывать меню", expanded)
        compose.onNodeWithText("Оформление").assertIsDisplayed()
        compose.onNodeWithContentDescription("Открыть меню").assertDoesNotExist()

        val interactionsBefore = interactions
        compose.onNodeWithText("Оформление").performClick()
        assertTrue(
            "Нажатие на действие меню должно отмечаться как взаимодействие",
            interactions > interactionsBefore,
        )
        assertEquals("Клик внутри панели не должен срабатывать как клик снаружи", 1, outsideTaps)
        assertTrue("Клик внутри панели не должен сворачивать меню", expanded)
    }

    @Test
    fun cornerButtonStaysAtRightDuringCollapseAnimationAndAfterHostShrinks() {
        var expanded by mutableStateOf(true)
        compose.setContent {
            ReaderChrome(
                state = ReaderUiState.Idle,
                menuExpanded = expanded,
                callbacks = ReaderChromeCallbacks(
                    onOpenDocument = {},
                    onMenuOutsideTap = { expanded = false },
                ),
            )
        }
        compose.waitForIdle()
        val expandedRootWidth = compose.onRoot().fetchSemanticsNode().boundsInRoot.width

        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            click(Offset(width / 2f, height - 10f))
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(80)
        compose.waitForIdle()

        val rootWidth = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
        assertTrue(
            "На середине exit-анимации корень ещё должен занимать раскрытую ширину",
            rootWidth >= expandedRootWidth * 0.95f,
        )
        compose.onNodeWithContentDescription("Открыть меню").assertDoesNotExist()
        assertFalse(expanded)

        compose.mainClock.advanceTimeBy(300)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val collapsedRootWidth = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
        val finalButton = compose.onNodeWithContentDescription("Открыть меню").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "После exit-анимации корень должен сжаться до области кнопки",
            collapsedRootWidth < expandedRootWidth * 0.5f,
        )
        assertTrue(
            "После сворачивания кнопка должна остаться справа в уменьшенном хосте",
            finalButton.right > collapsedRootWidth * 0.8f,
        )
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

    @Test
    fun menuTimerPausesDuringDesignDialogAndResumesAfterDismiss() {
        val viewModel = ReaderViewModel(RendererRegistry(emptyList(), emptyList()))

        compose.setContent {
            val expanded by viewModel.menuExpanded.collectAsState()
            val autoHideMillis by viewModel.menuAutoHideMillis.collectAsState()
            ReaderChrome(
                state = ReaderUiState.Idle,
                menuExpanded = expanded,
                menuAutoHideMillis = autoHideMillis,
                callbacks = ReaderChromeCallbacks(
                    onOpenDocument = {},
                    onMenuToggle = viewModel::toggleMenu,
                    onMenuOutsideTap = viewModel::collapseMenu,
                    onMenuInteraction = viewModel::notifyMenuInteraction,
                    onMenuHoldChanged = viewModel::setMenuTimerHeld,
                    onMenuAutoHideChanged = viewModel::setMenuAutoHideMillis,
                ),
            )
        }
        compose.waitForIdle()

        compose.onNodeWithText("Оформление").performClick()
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.SECONDS)
        compose.waitForIdle()
        assertTrue("Пока открыт диалог, меню не должно сворачиваться", viewModel.menuExpanded.value)

        compose.onNodeWithText("Готово").performClick()
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idleFor(1_500, TimeUnit.MILLISECONDS)
        compose.waitForIdle()
        assertTrue("После закрытия диалога таймер должен снова работать", viewModel.menuExpanded.value)
        shadowOf(Looper.getMainLooper()).idleFor(1_600, TimeUnit.MILLISECONDS)
        compose.waitForIdle()
        assertFalse("Через 3 секунды после закрытия диалога меню должно свернуться", viewModel.menuExpanded.value)

        compose.onNodeWithContentDescription("Открыть меню").performClick()
        compose.waitForIdle()
        assertTrue(viewModel.menuExpanded.value)
        shadowOf(Looper.getMainLooper()).idleFor(3_000, TimeUnit.MILLISECONDS)
        compose.waitForIdle()
        assertFalse("Ручное раскрытие снова запускает таймер", viewModel.menuExpanded.value)
    }

    @Test
    fun menuTimerSurvivesOpeningAndClosingInlineDocumentSettings() {
        val viewModel = ReaderViewModel(RendererRegistry(emptyList(), emptyList()))
        val ready = readyStateWithSettings()

        compose.setContent {
            val expanded by viewModel.menuExpanded.collectAsState()
            val autoHideMillis by viewModel.menuAutoHideMillis.collectAsState()
            ReaderChrome(
                state = ready,
                menuExpanded = expanded,
                menuAutoHideMillis = autoHideMillis,
                callbacks = ReaderChromeCallbacks(
                    onMenuToggle = viewModel::toggleMenu,
                    onMenuOutsideTap = viewModel::collapseMenu,
                    onMenuInteraction = viewModel::notifyMenuInteraction,
                    onMenuHoldChanged = viewModel::setMenuTimerHeld,
                    onMenuAutoHideChanged = viewModel::setMenuAutoHideMillis,
                ),
            )
        }
        compose.waitForIdle()

        compose.onNodeWithText("Настройки").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Тема документа").assertIsDisplayed()
        shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.SECONDS)
        compose.waitForIdle()
        assertTrue("Пока открыты встроенные настройки, меню не должно сворачиваться", viewModel.menuExpanded.value)

        compose.onNodeWithText("Скрыть настройки").performClick()
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idleFor(1_500, TimeUnit.MILLISECONDS)
        compose.waitForIdle()
        assertTrue("После закрытия настроек таймер должен снова работать", viewModel.menuExpanded.value)
        shadowOf(Looper.getMainLooper()).idleFor(1_600, TimeUnit.MILLISECONDS)
        compose.waitForIdle()
        assertFalse("После закрытия настроек меню должно свернуться по таймеру", viewModel.menuExpanded.value)

        compose.onNodeWithContentDescription("Открыть меню").performClick()
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idleFor(3_000, TimeUnit.MILLISECONDS)
        compose.waitForIdle()
        assertFalse("После ручного раскрытия таймер должен работать", viewModel.menuExpanded.value)
    }

    @Test
    fun externalWebsiteShowsConfirmationWithStayAndGoInsteadOfNotice() {
        val base = readyStateWithSettings()
        var state by mutableStateOf(
            base.copy(pendingExternalLink = "https://example.org/docs"),
        )
        var dismissals = 0
        var openedUrl: String? = null
        var openedBase: String? = null
        compose.setContent {
            ReaderChrome(
                state = state,
                callbacks = ReaderChromeCallbacks(
                    onDismissExternalLink = {
                        dismissals += 1
                        state = state.copy(
                            pendingExternalLink = null,
                            pendingExternalLinkBase = null,
                        )
                    },
                    onOpenExternalLink = { url, baseUri ->
                        openedUrl = url
                        openedBase = baseUri
                        state = state.copy(
                            pendingExternalLink = null,
                            pendingExternalLinkBase = null,
                        )
                    },
                ),
            )
        }
        compose.waitForIdle()

        compose.onNodeWithText("Внешняя ссылка (не открывается автоматически): https://example.org/docs")
            .assertDoesNotExist()
        compose.onNodeWithText("Переход на внешний сайт").assertIsDisplayed()
        compose.onNodeWithText("https://example.org/docs").assertIsDisplayed()
        compose.onNodeWithText("Остаться").assertIsDisplayed()
        compose.onNodeWithText("Перейти").assertIsDisplayed()

        compose.onNodeWithText("Остаться").performClick()
        compose.waitForIdle()
        assertEquals(1, dismissals)
        assertNull(openedUrl)
        compose.onNodeWithText("Переход на внешний сайт").assertDoesNotExist()

        state = state.copy(pendingExternalLink = "https://example.org/next")
        compose.waitForIdle()
        compose.onNodeWithText("Перейти").performClick()
        compose.waitForIdle()
        assertEquals("https://example.org/next", openedUrl)
        assertNull(openedBase)
        compose.onNodeWithText("Переход на внешний сайт").assertDoesNotExist()
    }

    @Test
    fun externalLinkConfirmationAppearsImmediatelyWhenMenuIsCollapsed() {
        val ready = readyStateWithSettings().copy(
            pendingExternalLink = "https://example.org/collapsed",
        )
        compose.setContent {
            ReaderChrome(
                state = ready,
                menuExpanded = false,
                callbacks = ReaderChromeCallbacks(),
            )
        }
        compose.waitForIdle()

        // Панель меню в этом состоянии не композируется, но подтверждение
        // перехода обязано быть видно без дополнительного раскрытия меню.
        compose.onNodeWithText("Переход на внешний сайт").assertIsDisplayed()
        compose.onNodeWithText("Остаться").assertIsDisplayed()
        compose.onNodeWithText("Перейти").assertIsDisplayed()
        compose.onNodeWithContentDescription("Открыть меню").assertIsDisplayed()
    }

    @Test
    fun localFileLinkShowsFileConfirmationAndPassesOriginalDocumentAsBase() {
        val baseUri = "content://com.example.docs/document/reader%3Asample.md"
        var state by mutableStateOf(
            readyStateWithSettings().copy(
                pendingExternalLink = "../files/other.pdf#page=2",
                pendingExternalLinkBase = baseUri,
            ),
        )
        var opened: Pair<String, String?>? = null
        compose.setContent {
            ReaderChrome(
                state = state,
                callbacks = ReaderChromeCallbacks(
                    onOpenExternalLink = { url, base ->
                        opened = url to base
                        state = state.copy(
                            pendingExternalLink = null,
                            pendingExternalLinkBase = null,
                        )
                    },
                    onDismissExternalLink = {
                        state = state.copy(
                            pendingExternalLink = null,
                            pendingExternalLinkBase = null,
                        )
                    },
                ),
            )
        }
        compose.waitForIdle()

        compose.onNodeWithText("Открыть другой файл").assertIsDisplayed()
        compose.onNodeWithText("../files/other.pdf#page=2").assertIsDisplayed()
        compose.onNodeWithText("Остаться").assertIsDisplayed()
        compose.onNodeWithText("Открыть").assertIsDisplayed().performClick()
        compose.waitForIdle()

        assertEquals("../files/other.pdf#page=2" to baseUri, opened)
        compose.onNodeWithText("Открыть другой файл").assertDoesNotExist()
    }

    @Test
    fun externalOpenPromptOffersAddOrReadOnlyAndCallsCorrespondingActions() {
        var prompt by mutableStateOf<ExternalOpenPrompt?>(ExternalOpenPrompt("external.md"))
        var added = 0
        var declined = 0
        compose.setContent {
            ReaderChrome(
                state = ReaderUiState.Idle,
                externalOpenPrompt = prompt,
                callbacks = ReaderChromeCallbacks(
                    onAcceptExternalOpen = {
                        added += 1
                        prompt = null
                    },
                    onDeclineExternalOpen = {
                        declined += 1
                        prompt = null
                    },
                ),
            )
        }
        compose.waitForIdle()

        compose.onNodeWithText("Добавить файл в библиотеку?").assertIsDisplayed()
        compose.onNodeWithText("external.md").assertIsDisplayed()
        compose.onNodeWithText("Добавить в библиотеку").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(1, added)
        assertEquals(0, declined)

        prompt = ExternalOpenPrompt("readonly.txt")
        compose.waitForIdle()
        compose.onNodeWithText("Добавить файл в библиотеку?").assertIsDisplayed()
        compose.onNodeWithText("readonly.txt").assertIsDisplayed()
        compose.onNodeWithText("Не добавлять").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(1, added)
        assertEquals(1, declined)
        compose.onNodeWithText("Добавить файл в библиотеку?").assertDoesNotExist()
    }

    @Test
    fun failedExternalLinkShowsHostMessageUntilDismissed() {
        var message by mutableStateOf<String?>("Не удалось открыть ссылку: подходящее приложение не найдено")
        compose.setContent {
            ReaderChrome(
                state = readyStateWithSettings(),
                linkMessage = message,
                callbacks = ReaderChromeCallbacks(
                    onDismissLinkMessage = { message = null },
                ),
            )
        }
        compose.waitForIdle()

        compose.onNodeWithText("Не удалось открыть ссылку: подходящее приложение не найдено")
            .assertIsDisplayed()
        compose.onNodeWithText("Ссылка не открылась").assertIsDisplayed()
        compose.onNodeWithText("Понятно").performClick()
        compose.waitForIdle()
        assertNull(message)
    }

    private fun readyStateWithSettings(): ReaderUiState.Ready {
        val documentId = DocumentId("menu-settings")
        val capabilities = RenderCapabilities(
            layout = LayoutKind.FLOW,
            navigation = emptySet(),
            toc = false,
            selection = false,
            search = false,
            zoom = emptySet(),
            appearance = setOf(AppearanceOption.THEME),
            pageJump = false,
            stepNavigation = false,
        )
        val document = RenderedDocument(
            descriptor = DocumentDescriptor(documentId, "menu-settings.fake", DocumentFormat.TXT, 10),
            title = "Меню и настройки",
            authors = emptyList(),
            capabilities = capabilities,
            toc = emptyList(),
        )
        val renderState = RenderState(
            phase = RenderState.Phase.READY,
            progress = ReadingProgress.Fraction(0.5),
            preferences = RenderPreferences(),
        )
        return ReaderUiState.Ready(
            document = document,
            title = document.title!!,
            locator = Locator(documentId, PositionAnchor.Flow("fake-flow", null, "position"), 0.5),
            progress = renderState.progress,
            preferences = renderState.preferences,
            actions = ReaderActions.from(document, renderState),
        )
    }
}
