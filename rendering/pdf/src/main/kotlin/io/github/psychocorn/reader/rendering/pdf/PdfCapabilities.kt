package io.github.psychocorn.reader.rendering.pdf

import android.annotation.SuppressLint
import androidx.pdf.PdfDocument
import androidx.pdf.PdfFeature
import io.github.psychocorn.reader.rendering.api.model.LayoutKind
import io.github.psychocorn.reader.rendering.api.model.NavigationMode
import io.github.psychocorn.reader.rendering.api.model.RenderCapabilities
import io.github.psychocorn.reader.rendering.api.model.ZoomMode

/**
 * Возможности PDF-документа по фактическим ответам AndroidX PDF.
 *
 * Выделение и поиск не выводятся из `SDK_INT` в оболочке: адаптер спрашивает
 * `PdfDocument.isFeatureSupported(...)` у конкретного документа (на старых
 * SDK/без SDK Extension 13 библиотека честно вернёт `false`). Оглавления у
 * AndroidX PDF нет → `toc = false` и пустой список. Оформление и масштаб
 * текста не поддержаны; масштаб жестами — штатный `PINCH`.
 */
@SuppressLint("RestrictedApi")
internal object PdfCapabilities {
    fun from(document: PdfDocument): RenderCapabilities {
        fun supported(feature: PdfFeature): Boolean =
            try {
                document.isFeatureSupported(feature)
            } catch (_: Throwable) {
                false
            }

        return RenderCapabilities(
            layout = LayoutKind.FIXED_PAGES,
            navigation = setOf(NavigationMode.SCROLL, NavigationMode.INTERNAL_LINKS),
            toc = false,
            selection = supported(PdfFeature.TEXT_SELECTION),
            search = supported(PdfFeature.SEARCH),
            zoom = setOf(ZoomMode.PINCH),
            appearance = emptySet(),
            pageJump = true,
            stepNavigation = true,
        )
    }
}
