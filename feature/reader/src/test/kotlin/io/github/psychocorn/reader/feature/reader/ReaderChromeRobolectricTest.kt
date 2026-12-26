package io.github.psychocorn.reader.feature.reader

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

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
}
