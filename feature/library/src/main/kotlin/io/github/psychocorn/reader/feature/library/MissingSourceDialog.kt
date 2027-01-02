package io.github.psychocorn.reader.feature.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.psychocorn.reader.core.library.model.SourceIssue
import io.github.psychocorn.reader.core.library.model.SourceIssueKind
import io.github.psychocorn.reader.core.library.model.SourceUnavailableReason

/**
 * Модальный диалог для книги, источник которой сейчас нельзя открыть.
 *
 * Показывается поверх экрана читалки или библиотеки и поэтому использует
 * ambient-тему [MaterialTheme]; вызывающий экран должен находиться внутри
 * `ReaderDesignTheme` (например, `ReaderChrome` или `LibraryFragment`).
 * [SourceIssue.bookId] остаётся стабильным идентификатором записи: отмена
 * ничего не меняет, восстановление и удаление выполняет хост.
 */
@Composable
fun MissingSourceDialog(
    issue: SourceIssue,
    onRelink: () -> Unit,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
) {
    val content = missingSourceContent(issue)
    AlertDialog(
        onDismissRequest = onCancel,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(content.title) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = issue.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = content.explanation,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(2.dp))
                Button(
                    onClick = onRelink,
                    modifier = Modifier.fillMaxWidth(),
                    shape = CircleShape,
                ) {
                    Text("Указать файл заново")
                }
                OutlinedButton(
                    onClick = onDelete,
                    modifier = Modifier.fillMaxWidth(),
                    shape = CircleShape,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                    border = BorderStroke(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.55f),
                    ),
                ) {
                    Text("Удалить из библиотеки")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onCancel) {
                Text("Отмена")
            }
        },
    )
}

private data class MissingSourceContent(
    val title: String,
    val explanation: String,
)

private fun missingSourceContent(issue: SourceIssue): MissingSourceContent {
    val title = when (val kind = issue.kind) {
        is SourceIssueKind.Unavailable -> when (kind.reason) {
            SourceUnavailableReason.NOT_FOUND -> "Файл не найден"
            SourceUnavailableReason.ACCESS_LOST -> "Нет доступа к файлу"
            SourceUnavailableReason.UNREADABLE -> "Не удалось прочитать файл"
            SourceUnavailableReason.INTEGRITY_MISMATCH -> "Файл повреждён"
        }

        SourceIssueKind.ContentChanged -> "Файл изменился"
    }
    val explanation = when (issue.kind) {
        SourceIssueKind.ContentChanged ->
            "Содержимое файла изменилось. Чтобы открыть его заново, укажите файл и подтвердите новую версию."

        is SourceIssueKind.Unavailable ->
            "Источник файла недоступен, но запись сохранена. Укажите файл заново или удалите запись из библиотеки."
    }
    return MissingSourceContent(title = title, explanation = explanation)
}
