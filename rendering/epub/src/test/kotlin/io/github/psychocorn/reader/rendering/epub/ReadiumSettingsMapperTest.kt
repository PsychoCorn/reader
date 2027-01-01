@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package io.github.psychocorn.reader.rendering.epub

import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.LayoutKind
import io.github.psychocorn.reader.rendering.api.model.NavigationMode
import io.github.psychocorn.reader.rendering.api.model.ReaderTheme
import io.github.psychocorn.reader.rendering.api.model.RenderCapabilities
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.preferences.Theme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadiumSettingsMapperTest {

    @Test
    fun effectiveAppliesOnlyThemeAndTextScale() {
        val current = RenderPreferences(
            textScale = 1.1f,
            theme = ReaderTheme.LIGHT,
            fontFamily = "старый-шрифт",
            lineHeight = 1.3f,
            margins = 10f,
        )
        val requested = RenderPreferences(
            textScale = 1.25f,
            theme = ReaderTheme.DARK,
            fontFamily = "новый-шрифт",
            lineHeight = 2.0f,
            margins = 30f,
        )
        val effective = ReadiumSettingsMapper.effective(
            requested = requested,
            current = current,
            capabilities = capabilities(appearance = setOf(AppearanceOption.THEME), zoom = setOf(ZoomMode.TEXT_SIZE)),
        )
        assertEquals(
            RenderPreferences(
                textScale = 1.25f,
                theme = ReaderTheme.DARK,
                fontFamily = "старый-шрифт",
                lineHeight = 1.3f,
                margins = 10f,
            ),
            effective,
        )
    }

    @Test
    fun effectiveSupportsAllAppearanceOptionsLikeContract() {
        val current = RenderPreferences(
            textScale = 1.1f,
            theme = ReaderTheme.LIGHT,
            fontFamily = "старый",
            lineHeight = 1.3f,
            margins = 10f,
        )
        val requested = RenderPreferences(
            textScale = 1.25f,
            theme = ReaderTheme.SEPIA,
            fontFamily = "новый",
            lineHeight = 2.0f,
            margins = 30f,
        )
        assertEquals(
            requested,
            ReadiumSettingsMapper.effective(
                requested = requested,
                current = current,
                capabilities = capabilities(
                    appearance = AppearanceOption.entries.toSet(),
                    zoom = setOf(ZoomMode.TEXT_SIZE),
                ),
            ),
        )
        val reset = RenderPreferences(textScale = 1.0f, fontFamily = null, lineHeight = null, margins = null)
        assertEquals(
            reset,
            ReadiumSettingsMapper.effective(
                requested = reset,
                current = current,
                capabilities = capabilities(
                    appearance = AppearanceOption.entries.toSet(),
                    zoom = setOf(ZoomMode.TEXT_SIZE),
                ),
            ),
        )
    }

    @Test
    fun invalidValuesKeepCurrentValues() {
        val current = RenderPreferences(
            textScale = 1.1f,
            theme = ReaderTheme.LIGHT,
            fontFamily = "старый",
            lineHeight = 1.3f,
            margins = 10f,
        )
        val capabilities = capabilities(
            appearance = AppearanceOption.entries.toSet(),
            zoom = setOf(ZoomMode.TEXT_SIZE),
        )
        val invalidTextScales = listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        invalidTextScales.forEach { scale ->
            val effective = ReadiumSettingsMapper.effective(
                requested = RenderPreferences(textScale = scale),
                current = current,
                capabilities = capabilities,
            )
            assertEquals("textScale=$scale", 1.1f, effective.textScale)
        }
        val invalidLineHeights = listOf(0f, -2f, Float.NaN, Float.POSITIVE_INFINITY)
        invalidLineHeights.forEach { height ->
            val effective = ReadiumSettingsMapper.effective(
                requested = RenderPreferences(lineHeight = height),
                current = current,
                capabilities = capabilities,
            )
            assertEquals("lineHeight=$height", 1.3f, effective.lineHeight)
        }
        val invalidMargins = listOf(0f, -2f, Float.NaN, Float.POSITIVE_INFINITY)
        invalidMargins.forEach { margins ->
            val effective = ReadiumSettingsMapper.effective(
                requested = RenderPreferences(margins = margins),
                current = current,
                capabilities = capabilities,
            )
            assertEquals("margins=$margins", 10f, effective.margins)
        }
    }

    @Test
    fun unsupportedCapabilitiesKeepEverything() {
        val current = RenderPreferences(
            textScale = 1.1f,
            theme = ReaderTheme.SEPIA,
            fontFamily = "старый",
            lineHeight = 1.3f,
            margins = 10f,
        )
        val requested = RenderPreferences(
            textScale = 1.5f,
            theme = ReaderTheme.DARK,
            fontFamily = "новый",
            lineHeight = 2f,
            margins = 30f,
        )
        val effective = ReadiumSettingsMapper.effective(
            requested = requested,
            current = current,
            capabilities = capabilities(appearance = emptySet(), zoom = emptySet()),
        )
        assertEquals(current, effective)
    }

    @Test
    fun epubPreferencesMapThemeAndFontSize() {
        fun map(theme: ReaderTheme, scale: Float = 1f): EpubPreferences =
            ReadiumSettingsMapper.toEpubPreferences(
                RenderPreferences(
                    textScale = scale,
                    theme = theme,
                    fontFamily = "игнорируется",
                    lineHeight = 2f,
                    margins = 20f,
                ),
            )

        assertEquals(EpubPreferences(fontSize = 1.0, theme = null), map(ReaderTheme.SYSTEM))
        assertEquals(EpubPreferences(fontSize = 1.0, theme = Theme.LIGHT), map(ReaderTheme.LIGHT))
        assertEquals(EpubPreferences(fontSize = 1.0, theme = Theme.SEPIA), map(ReaderTheme.SEPIA))
        assertEquals(EpubPreferences(fontSize = 1.0, theme = Theme.DARK), map(ReaderTheme.DARK))
        assertEquals(
            EpubPreferences(fontSize = 1.25, theme = Theme.DARK),
            map(ReaderTheme.DARK, scale = 1.25f),
        )

        val unsupportedFields = ReadiumSettingsMapper.toEpubPreferences(
            RenderPreferences(
                textScale = 1.25f,
                theme = ReaderTheme.LIGHT,
                fontFamily = "contract-serif",
                lineHeight = 2.4f,
                margins = 48f,
            ),
        )
        assertEquals(1.25, unsupportedFields.fontSize)
        assertNull(unsupportedFields.fontFamily)
        assertNull(unsupportedFields.lineHeight)
        assertNull(unsupportedFields.pageMargins)
        assertNull(unsupportedFields.typeScale)

        assertEquals(
            EpubPreferences(fontSize = null, theme = Theme.LIGHT),
            ReadiumSettingsMapper.toEpubPreferences(
                RenderPreferences(textScale = 0f, theme = ReaderTheme.LIGHT),
            ),
        )
    }

    private fun capabilities(
        appearance: Set<AppearanceOption>,
        zoom: Set<ZoomMode>,
    ): RenderCapabilities = RenderCapabilities(
        layout = LayoutKind.FLOW,
        navigation = setOf(NavigationMode.PAGINATED, NavigationMode.INTERNAL_LINKS),
        toc = false,
        selection = true,
        search = false,
        zoom = zoom,
        appearance = appearance,
        pageJump = false,
        stepNavigation = true,
    )
}
