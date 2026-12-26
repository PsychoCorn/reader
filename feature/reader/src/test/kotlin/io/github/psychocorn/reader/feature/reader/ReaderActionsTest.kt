package io.github.psychocorn.reader.feature.reader

import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.LayoutKind
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.NavigationMode
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.RenderedDocument
import io.github.psychocorn.reader.rendering.api.model.RenderCapabilities
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.model.TocEntry
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import io.github.psychocorn.reader.rendering.api.session.RenderState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderActionsTest {
    private val documentId = DocumentId("actions-doc")
    private val tocTarget = Locator(documentId, PositionAnchor.Flow("test-flow", null, "toc-target"))
    private val tocEntry = TocEntry("toc-0", "Глава", tocTarget)

    @Test
    fun emptyCapabilitiesDoNotInventActions() {
        val document = document(RenderCapabilities(
            layout = LayoutKind.FLOW,
            navigation = emptySet(),
            toc = false,
            selection = false,
            search = false,
            zoom = emptySet(),
            appearance = emptySet(),
            pageJump = false,
            stepNavigation = false,
        ), toc = listOf(tocEntry))
        val state = readyState(
            progress = ReadingProgress.Pages(1, 5),
            canGoForward = true,
            canGoBackward = true,
        )

        val actions = ReaderActions.from(document, state)

        assertFalse(actions.showToc)
        assertFalse(actions.showPageJump)
        assertFalse(actions.showStepNavigation)
        assertFalse(actions.canGoForward)
        assertFalse(actions.canGoBackward)
        assertFalse(actions.showTheme)
        assertFalse(actions.showTextSize)
        assertFalse(actions.showSettings)
    }

    @Test
    fun tocRequiresBothCapabilityAndNonEmptyEntries() {
        val withEntries = document(baseCapabilities(toc = true), toc = listOf(tocEntry))
        assertTrue(ReaderActions.from(withEntries, readyState()).showToc)

        val emptyToc = document(baseCapabilities(toc = true), toc = emptyList())
        assertFalse(
            "Одной возможности toc недостаточно без непустого оглавления",
            ReaderActions.from(emptyToc, readyState()).showToc,
        )

        val disabledToc = document(baseCapabilities(toc = false), toc = listOf(tocEntry))
        assertFalse(
            "Список без подтверждённой возможности не показывается",
            ReaderActions.from(disabledToc, readyState()).showToc,
        )
    }

    @Test
    fun pageJumpRequiresCapabilityAndStablePagesProgress() {
        val document = document(baseCapabilities(pageJump = true))

        assertTrue(
            ReaderActions.from(document, readyState(progress = ReadingProgress.Pages(1, 4))).showPageJump,
        )
        assertFalse(
            ReaderActions.from(document, readyState(progress = ReadingProgress.Fraction(0.5))).showPageJump,
        )
        assertFalse(
            ReaderActions.from(document, readyState(progress = null)).showPageJump,
        )
        assertFalse(
            ReaderActions.from(
                document(baseCapabilities(pageJump = false)),
                readyState(progress = ReadingProgress.Pages(1, 4)),
            ).showPageJump,
        )
    }

    @Test
    fun stepButtonsFollowCapabilityAndStateBoundaries() {
        val document = document(baseCapabilities(stepNavigation = true))

        val middle = ReaderActions.from(
            document,
            readyState(canGoForward = true, canGoBackward = true),
        )
        assertTrue(middle.showStepNavigation)
        assertTrue(middle.canGoForward)
        assertTrue(middle.canGoBackward)

        val loading = ReaderActions.from(
            document,
            readyState(phase = RenderState.Phase.LOADING, canGoForward = true, canGoBackward = true),
        )
        assertTrue("Кнопки остаются в разметке, но недоступны вне READY", loading.showStepNavigation)
        assertFalse(loading.canGoForward)
        assertFalse(loading.canGoBackward)

        val noCapability = ReaderActions.from(
            document(baseCapabilities(stepNavigation = false)),
            readyState(canGoForward = true, canGoBackward = true),
        )
        assertFalse(noCapability.showStepNavigation)
        assertFalse(noCapability.canGoForward)
        assertFalse(noCapability.canGoBackward)
    }

    @Test
    fun appearanceAndZoomProjectionsComeFromCapabilitySets() {
        val document = document(baseCapabilities(
            appearance = setOf(AppearanceOption.THEME, AppearanceOption.MARGINS),
            zoom = setOf(ZoomMode.PINCH, ZoomMode.TEXT_SIZE),
        ))

        val actions = ReaderActions.from(document, readyState())
        assertEquals(setOf(AppearanceOption.THEME, AppearanceOption.MARGINS), actions.appearanceOptions)
        assertEquals(setOf(ZoomMode.PINCH, ZoomMode.TEXT_SIZE), actions.zoomModes)
        assertTrue(actions.showTheme)
        assertTrue(actions.showTextSize)
        assertTrue(actions.showSettings)

        val pinchOnly = ReaderActions.from(
            document(baseCapabilities(appearance = emptySet(), zoom = setOf(ZoomMode.PINCH))),
            readyState(),
        )
        assertFalse(pinchOnly.showTheme)
        assertFalse(pinchOnly.showTextSize)
        assertFalse(pinchOnly.showSettings)
    }

    @Test
    fun sameCapabilitiesOnDifferentFormatsProduceIdenticalActions() {
        val capabilities = baseCapabilities(
            toc = true,
            pageJump = true,
            stepNavigation = true,
            appearance = setOf(AppearanceOption.THEME),
            zoom = setOf(ZoomMode.TEXT_SIZE),
        )
        val state = readyState(
            progress = ReadingProgress.Pages(2, 6),
            canGoForward = true,
            canGoBackward = true,
        )
        val pdf = document(capabilities, format = DocumentFormat.PDF, toc = listOf(tocEntry))
        val txt = document(capabilities, format = DocumentFormat.TXT, toc = listOf(tocEntry))

        assertEquals(ReaderActions.from(pdf, state), ReaderActions.from(txt, state))
    }

    private fun baseCapabilities(
        toc: Boolean = false,
        pageJump: Boolean = false,
        stepNavigation: Boolean = false,
        appearance: Set<AppearanceOption> = emptySet(),
        zoom: Set<ZoomMode> = emptySet(),
    ) = RenderCapabilities(
        layout = LayoutKind.FLOW,
        navigation = setOf(NavigationMode.SCROLL),
        toc = toc,
        selection = false,
        search = false,
        zoom = zoom,
        appearance = appearance,
        pageJump = pageJump,
        stepNavigation = stepNavigation,
    )

    private fun document(
        capabilities: RenderCapabilities,
        toc: List<TocEntry> = emptyList(),
        format: DocumentFormat = DocumentFormat.TXT,
    ) = RenderedDocument(
        descriptor = DocumentDescriptor(documentId, "Документ", format, 10),
        title = "Документ",
        authors = emptyList(),
        capabilities = capabilities,
        toc = toc,
    )

    private fun readyState(
        phase: RenderState.Phase = RenderState.Phase.READY,
        progress: ReadingProgress? = null,
        canGoForward: Boolean = false,
        canGoBackward: Boolean = false,
    ) = RenderState(
        phase = phase,
        progress = progress,
        canGoForward = canGoForward,
        canGoBackward = canGoBackward,
        preferences = RenderPreferences(),
    )
}
