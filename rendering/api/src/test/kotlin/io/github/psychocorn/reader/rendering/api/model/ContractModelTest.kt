package io.github.psychocorn.reader.rendering.api.model

import io.github.psychocorn.reader.rendering.api.session.GoToResult
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContractModelTest {
    @Test
    fun documentFormatCoversExactlyTheTargetFormats() {
        assertEquals(
            listOf("PDF", "EPUB", "FB2", "DOCX", "HTML", "TXT", "MD"),
            DocumentFormat.entries.map { it.name },
        )
    }

    @Test
    fun renderStateDefaultsAreFormatIndependent() {
        val state = RenderState()

        assertEquals(RenderState.Phase.LOADING, state.phase)
        assertNull(state.locator)
        assertNull(state.progress)
        assertFalse(state.canGoForward)
        assertFalse(state.canGoBackward)
        assertEquals(RenderPreferences(), state.preferences)
        assertNull(state.failure)
    }

    @Test
    fun defaultPreferencesAreNeutral() {
        val preferences = RenderPreferences()

        assertEquals(1f, preferences.textScale)
        assertEquals(ReaderTheme.SYSTEM, preferences.theme)
        assertNull(preferences.fontFamily)
        assertNull(preferences.lineHeight)
        assertNull(preferences.margins)
    }

    @Test
    fun separateAnchorTypesRemainDistinctValueObjects() {
        val flow = PositionAnchor.Flow("scheme", "section", "value")
        val page = PositionAnchor.Page(0, null)

        assertEquals(flow, PositionAnchor.Flow("scheme", "section", "value"))
        assertNotEquals(flow, page)
        assertEquals(0, page.pageIndex)
    }

    @Test
    fun progressAndGoToResultsHaveStableValueSemantics() {
        assertEquals(ReadingProgress.Pages(1, 10), ReadingProgress.Pages(1, 10))
        assertEquals(ReadingProgress.Fraction(0.5), ReadingProgress.Fraction(0.5))
        assertEquals(GoToResult.Accepted, GoToResult.Accepted)
        assertNotEquals(GoToResult.WrongDocument, GoToResult.UnsupportedAnchor)
        assertNotEquals(GoToResult.OutOfRange, GoToResult.UnsupportedAnchor)
    }

    @Test
    fun capabilitiesDescribeSetsNotPromisesByLayout() {
        val capabilities = RenderCapabilities(
            layout = LayoutKind.FLOW,
            navigation = setOf(NavigationMode.INTERNAL_LINKS, NavigationMode.SCROLL),
            toc = false,
            selection = false,
            search = false,
            zoom = setOf(ZoomMode.TEXT_SIZE),
            appearance = setOf(AppearanceOption.THEME),
            pageJump = false,
            stepNavigation = true,
        )

        assertTrue(NavigationMode.SCROLL in capabilities.navigation)
        assertFalse(NavigationMode.PAGINATED in capabilities.navigation)
        assertTrue(capabilities.stepNavigation)
        assertEquals(LayoutKind.FLOW, capabilities.layout)
    }

    @Test
    fun failuresAreDistinctTypedReasons() {
        val reasons: List<RenderFailure> = listOf(
            RenderFailure.UnsupportedFormat,
            RenderFailure.CorruptedOrUnreadable,
            RenderFailure.PasswordRequired,
            RenderFailure.TooLarge,
            RenderFailure.EngineUnavailable,
            RenderFailure.Internal,
        )

        assertEquals("Все причины отказа должны быть различимы", reasons.size, reasons.toSet().size)
    }
}
