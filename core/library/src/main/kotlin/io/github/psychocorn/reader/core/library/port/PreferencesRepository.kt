package io.github.psychocorn.reader.core.library.port

import io.github.psychocorn.reader.rendering.api.model.RenderPreferences

interface PreferencesRepository {
    suspend fun load(): RenderPreferences

    suspend fun save(preferences: RenderPreferences)
}
