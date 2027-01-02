package io.github.psychocorn.reader.core.library.model

/** Стабильный идентификатор записи библиотеки; не входит в Locator. */
@JvmInline
value class BookId(val value: String)

/** Идентификатор закладки. */
@JvmInline
value class BookmarkId(val value: String)

/**
 * Строковое представление content://-URI. Домен намеренно не зависит от
 * android.net.Uri; платформенный шлюз разбирает строку сам.
 */
@JvmInline
value class ContentUri(val value: String)
