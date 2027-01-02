package io.github.psychocorn.reader.platform.library.db

import io.github.psychocorn.reader.core.library.port.PreferencesRepository
import io.github.psychocorn.reader.rendering.api.model.ReaderTheme
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences

/**
 * Глобальные выбранные пользователем настройки чтения (строка id = 1).
 * Эффективные значения, отфильтрованные движком, сюда не записываются.
 */
class SqlitePreferencesRepository(
    private val database: SqlDatabase,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : PreferencesRepository {
    override suspend fun load(): RenderPreferences = database.read { connection ->
        val row = connection.query(
            "SELECT text_scale, theme, font_family, line_height, margins FROM reader_preferences WHERE id = 1",
        ).firstOrNull() ?: return@read RenderPreferences()
        val theme = runCatching { ReaderTheme.valueOf(row.string("theme")) }
            .getOrDefault(ReaderTheme.SYSTEM)
        RenderPreferences(
            textScale = row.double("text_scale").toFloat().takeIf { it > 0f } ?: 1f,
            theme = theme,
            fontFamily = row.stringOrNull("font_family"),
            lineHeight = row.doubleOrNull("line_height")?.toFloat(),
            margins = row.doubleOrNull("margins")?.toFloat(),
        )
    }

    override suspend fun save(preferences: RenderPreferences) {
        require(preferences.textScale.isFinite() && preferences.textScale > 0f) {
            "textScale должен быть положительным конечным числом"
        }
        val lineHeight = preferences.lineHeight?.takeIf { it.isFinite() }
        val margins = preferences.margins?.takeIf { it.isFinite() }
        database.write { connection ->
            connection.execSQL(
                """
                INSERT OR REPLACE INTO reader_preferences(
                    id, text_scale, theme, font_family, line_height, margins, updated_at
                ) VALUES(1, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                listOf(
                    preferences.textScale.toDouble(),
                    preferences.theme.name,
                    preferences.fontFamily,
                    lineHeight?.toDouble(),
                    margins?.toDouble(),
                    clock(),
                ),
            )
        }
    }
}
