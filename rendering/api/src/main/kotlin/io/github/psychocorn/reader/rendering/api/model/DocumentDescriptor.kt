package io.github.psychocorn.reader.rendering.api.model

import android.net.Uri
import java.io.File

data class DocumentDescriptor(
    val id: DocumentId,
    val displayName: String,
    val format: DocumentFormat,
    val sizeBytes: Long?,
)

/**
 * Локальный источник на время сеанса.
 *
 * Файлом и его временным каталогом владеет оболочка (ViewModel/DocumentLease),
 * а не движок. Движок получает локальную копию, а не исходный SAF-URI.
 */
interface DocumentSource {
    val descriptor: DocumentDescriptor
    val file: File
    val uri: Uri
}
