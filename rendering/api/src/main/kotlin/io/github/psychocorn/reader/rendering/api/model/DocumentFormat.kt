package io.github.psychocorn.reader.rendering.api.model

/**
 * Форматы, которые входят в целевую модель приложения.
 *
 * Наличие значения в перечислении не означает, что для него есть движок или
 * поддержка чтения. Это только метка для выбора движка и тестов.
 */
enum class DocumentFormat {
    PDF,
    EPUB,
    FB2,
    DOCX,
    HTML,
    TXT,
    MD,
}
