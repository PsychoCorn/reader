package io.github.psychocorn.reader.rendering.epub

import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import kotlinx.coroutines.flow.StateFlow
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.shared.publication.Locator as ReadiumLocator

/**
 * Тонкая прослойка между логическим сеансом и конкретным представлением
 * Readium. В приложении это [EpubNavigatorFragment]; в тестах — управляемая
 * замена, позволяющая прогнать общий контракт без WebView.
 */
internal interface ReadiumNavigatorAttachment {
    val currentLocator: StateFlow<ReadiumLocator>

    fun go(locator: ReadiumLocator, animated: Boolean): Boolean

    fun submitPreferences(preferences: EpubPreferences)

    /** Освобождает только представление; Publication принадлежит сеансу. */
    fun close()
}

internal fun interface ReadiumNavigatorAttacher {
    fun attach(
        host: ReaderSurfaceHost,
        session: ReadiumSession,
        initialLocator: ReadiumLocator?,
        initialPreferences: EpubPreferences,
    ): ReadiumNavigatorAttachment
}
