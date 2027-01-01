package io.github.psychocorn.reader.rendering.pdf

import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.LayoutKind
import io.github.psychocorn.reader.rendering.api.model.NavigationMode
import io.github.psychocorn.reader.rendering.api.model.RenderCapabilities
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.model.ReaderTheme
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import org.junit.Assert.assertEquals
import org.junit.Test

class PdfPreferencesMapperTest {
    private val pdfCapabilities = RenderCapabilities(
        layout = LayoutKind.FIXED_PAGES,
        navigation = setOf(NavigationMode.SCROLL, NavigationMode.INTERNAL_LINKS),
        toc = false,
        selection = true,
        search = true,
        zoom = setOf(ZoomMode.PINCH),
        appearance = emptySet(),
        pageJump = true,
        stepNavigation = true,
    )

    @Test
    fun realPdfCapabilitiesKeepAllPreviousPreferences() {
        val current = RenderPreferences(textScale = 1.0f)
        val requested = RenderPreferences(
            textScale = 1.4f,
            theme = ReaderTheme.DARK,
            fontFamily = "serif",
            lineHeight = 1.8f,
            margins = 24f,
        )
        assertEquals(
            "У PDF нет appearance и нет TEXT_SIZE: эффективные значения не меняются",
            current,
            PdfPreferencesMapper.effectivePreferences(requested, current, pdfCapabilities),
        )
    }

    @Test
    fun supportedFieldsAreAppliedAndUnsupportedPreserved() {
        val current = RenderPreferences(
            textScale = 1.0f,
            theme = ReaderTheme.LIGHT,
            fontFamily = "old",
            lineHeight = 1.2f,
            margins = 8f,
        )
        val requested = RenderPreferences(
            textScale = 1.3f,
            theme = ReaderTheme.SEPIA,
            fontFamily = "new",
            lineHeight = 1.7f,
            margins = 20f,
        )

        val onlyTextScale = pdfCapabilities.copy(zoom = setOf(ZoomMode.PINCH, ZoomMode.TEXT_SIZE))
        assertEquals(
            current.copy(textScale = 1.3f),
            PdfPreferencesMapper.effectivePreferences(requested, current, onlyTextScale),
        )

        val onlyTheme = pdfCapabilities.copy(appearance = setOf(AppearanceOption.THEME))
        assertEquals(
            current.copy(theme = ReaderTheme.SEPIA),
            PdfPreferencesMapper.effectivePreferences(requested, current, onlyTheme),
        )

        val onlyFont = pdfCapabilities.copy(appearance = setOf(AppearanceOption.FONT_FAMILY))
        assertEquals(
            current.copy(fontFamily = "new"),
            PdfPreferencesMapper.effectivePreferences(requested, current, onlyFont),
        )

        val onlyLineHeight = pdfCapabilities.copy(appearance = setOf(AppearanceOption.LINE_HEIGHT))
        assertEquals(
            current.copy(lineHeight = 1.7f),
            PdfPreferencesMapper.effectivePreferences(requested, current, onlyLineHeight),
        )

        val onlyMargins = pdfCapabilities.copy(appearance = setOf(AppearanceOption.MARGINS))
        assertEquals(
            current.copy(margins = 20f),
            PdfPreferencesMapper.effectivePreferences(requested, current, onlyMargins),
        )
    }

    @Test
    fun allSupportedFieldsAreApplied() {
        val capabilities = pdfCapabilities.copy(
            zoom = setOf(ZoomMode.TEXT_SIZE),
            appearance = AppearanceOption.entries.toSet(),
        )
        val requested = RenderPreferences(
            textScale = 1.25f,
            theme = ReaderTheme.DARK,
            fontFamily = "contract-serif",
            lineHeight = 1.6f,
            margins = 18f,
        )
        assertEquals(
            requested,
            PdfPreferencesMapper.effectivePreferences(
                requested,
                RenderPreferences(),
                capabilities,
            ),
        )
    }

    @Test
    fun nullLineHeightAndMarginsClearPreviousValueWhenSupported() {
        val capabilities = RenderPreferencesTestSupport.allAppearanceCapabilities(pdfCapabilities)
        val current = RenderPreferences(lineHeight = 1.4f, margins = 12f, fontFamily = "font")
        val effective = PdfPreferencesMapper.effectivePreferences(
            RenderPreferences(lineHeight = null, margins = null, fontFamily = null),
            current,
            capabilities,
        )
        assertEquals(null, effective.lineHeight)
        assertEquals(null, effective.margins)
        assertEquals(null, effective.fontFamily)
    }

    @Test
    fun invalidNumericValuesKeepPreviousValues() {
        val capabilities = RenderPreferencesTestSupport.allAppearanceCapabilities(
            pdfCapabilities.copy(zoom = setOf(ZoomMode.TEXT_SIZE)),
        )
        val current = RenderPreferences(textScale = 1.1f, lineHeight = 1.3f, margins = 10f)
        val invalidValues = listOf(
            RenderPreferences(textScale = 0f, lineHeight = 0f, margins = 0f),
            RenderPreferences(textScale = -1f, lineHeight = -0.2f, margins = -3f),
            RenderPreferences(
                textScale = Float.NaN,
                lineHeight = Float.NaN,
                margins = Float.POSITIVE_INFINITY,
            ),
            RenderPreferences(
                textScale = Float.POSITIVE_INFINITY,
                lineHeight = Float.NEGATIVE_INFINITY,
                margins = Float.NaN,
            ),
        )
        invalidValues.forEach { requested ->
            assertEquals(
                "Некорректные числа не должны применяться: $requested",
                current,
                PdfPreferencesMapper.effectivePreferences(requested, current, capabilities),
            )
        }
    }

    @Test
    fun themeAndFontAreAppliedEvenToNullWhenSupported() {
        val capabilities = pdfCapabilities.copy(
            appearance = setOf(AppearanceOption.THEME, AppearanceOption.FONT_FAMILY),
        )
        val current = RenderPreferences(theme = ReaderTheme.SYSTEM, fontFamily = "old")
        val effective = PdfPreferencesMapper.effectivePreferences(
            RenderPreferences(theme = ReaderTheme.SYSTEM, fontFamily = null),
            current,
            capabilities,
        )
        assertEquals(ReaderTheme.SYSTEM, effective.theme)
        assertEquals(null, effective.fontFamily)
        assertEquals(current.textScale, effective.textScale)
        assertEquals(current.lineHeight, effective.lineHeight)
        assertEquals(current.margins, effective.margins)
    }
}

private object RenderPreferencesTestSupport {
    fun allAppearanceCapabilities(base: RenderCapabilities): RenderCapabilities =
        base.copy(appearance = AppearanceOption.entries.toSet())
}
