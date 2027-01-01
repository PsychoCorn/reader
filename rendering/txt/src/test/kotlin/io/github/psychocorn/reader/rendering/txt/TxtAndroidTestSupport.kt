package io.github.psychocorn.reader.rendering.txt

import android.net.Uri
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import java.io.File

/** Тестовые источники для Robolectric-тестов TXT (нужен настоящий android.net.Uri). */
internal object TxtAndroidTestSupport {
    fun source(
        file: File,
        format: DocumentFormat = DocumentFormat.TXT,
        id: String = "txt-test-document",
        onFileAccess: (() -> Unit)? = null,
    ): DocumentSource = object : DocumentSource {
        override val descriptor: DocumentDescriptor = DocumentDescriptor(
            id = DocumentId(id),
            displayName = file.name,
            format = format,
            sizeBytes = if (file.isFile) file.length() else null,
        )

        override val file: File
            get() {
                onFileAccess?.invoke()
                return file
            }

        override val uri: Uri = Uri.parse("content://test/$id")
    }
}
