package io.github.psychocorn.reader.feature.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.psychocorn.reader.core.library.model.BookId
import io.github.psychocorn.reader.core.library.model.ImportMode
import io.github.psychocorn.reader.core.library.model.LibraryEntry
import io.github.psychocorn.reader.core.library.model.SourceBinding
import io.github.psychocorn.reader.design.AppThemeState
import io.github.psychocorn.reader.design.LocalAppTheme
import io.github.psychocorn.reader.design.ReaderDesignTheme
import io.github.psychocorn.reader.design.buttonFillColor
import io.github.psychocorn.reader.design.glassColors
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import kotlin.math.roundToInt

/** Колбэки экрана библиотеки. Все действия приходят из UI. */
data class LibraryScreenCallbacks(
    val onOpenBook: (BookId) -> Unit = {},
    val onPickImport: (ImportMode) -> Unit = {},
    val onRequestDelete: (LibraryEntry) -> Unit = {},
    val onConfirmDelete: () -> Unit = {},
    val onCancelDelete: () -> Unit = {},
    val onConfirmRelink: () -> Unit = {},
    val onCancelRelink: () -> Unit = {},
    val onDismissMessage: () -> Unit = {},
)

internal const val LIBRARY_LIST_TEST_TAG: String = "library_list"
internal const val LIBRARY_ADD_LOADING_TEST_TAG: String = "library_add_loading"
internal const val LIBRARY_DELETE_MENU_ITEM_TEST_TAG: String = "library_delete_menu_item"

private const val MANAGED_TITLE: String = "Добавить копию в библиотеку"
private const val MANAGED_EXPLANATION: String = "Файл сохранится внутри приложения"
private const val LINKED_TITLE: String = "Связать с файлом"
private const val LINKED_EXPLANATION: String =
    "Файл останется у вас; при перемещении или удалении его нужно будет указать заново"

private const val ADD_BOOK_DIALOG_TITLE: String = "Новая книга"
private const val ADD_BOOK_DIALOG_HINT: String = "Выберите, как хранить файл."
private const val ADD_BUTTON_CONTENT_DESCRIPTION: String = "Добавить книгу"
private const val BOOK_OPEN_ACTION_LABEL: String = "Открыть книгу"
private const val BOOK_ACTIONS_CONTENT_DESCRIPTION: String = "Действия с книгой"

/**
 * Экран библиотеки в оформлении активной темы оболочки.
 *
 * Экран не различает движки и форматы чтения: он показывает записи
 * [LibraryUiState.entries], а добавление книги открывает отдельную форму по
 * нажатию на круглую кнопку «+». Выбор режима — локальное состояние UI, по
 * умолчанию и при каждом новом открытии формы [ImportMode.MANAGED].
 *
 * Карточка книги целиком открывает книгу; удаление доступно только из
 * выпадающего меню «троеточия» и требует подтверждения в [DeleteLibraryDialog].
 */
@Composable
fun LibraryScreen(
    state: LibraryUiState,
    themeState: AppThemeState,
    callbacks: LibraryScreenCallbacks,
    modifier: Modifier = Modifier,
) {
    ReaderDesignTheme(themeState) {
        var selectedMode by rememberSaveable { mutableStateOf(ImportMode.MANAGED) }
        var addDialogVisible by rememberSaveable { mutableStateOf(false) }
        val theme = LocalAppTheme.current
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            theme.colors.backgroundTop,
                            theme.colors.backgroundBottom,
                        ),
                    ),
                ),
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(LIBRARY_LIST_TEST_TAG)
                    .statusBarsPadding()
                    .navigationBarsPadding(),
                // Нижний отступ оставляет место плавающей кнопке «+», чтобы
                // последняя карточка оставалась доступной для прокрутки.
                contentPadding = PaddingValues(
                    start = 20.dp,
                    end = 20.dp,
                    top = 20.dp,
                    bottom = 104.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(key = "header") {
                    LibraryHeader()
                }
                state.message?.let { message ->
                    item(key = "message") {
                        MessageBanner(
                            message = message,
                            onDismiss = callbacks.onDismissMessage,
                        )
                    }
                }
                if (state.loading || state.busy) {
                    item(key = "loading") {
                        LoadingRow()
                    }
                }
                if (state.entries.isEmpty()) {
                    if (!state.loading && !state.busy) {
                        item(key = "empty") {
                            EmptyLibraryCard()
                        }
                    }
                } else {
                    items(
                        items = state.entries,
                        key = { entry -> entry.book.id.value },
                    ) { entry ->
                        LibraryEntryCard(
                            entry = entry,
                            onOpen = { callbacks.onOpenBook(entry.book.id) },
                            onRequestDelete = { callbacks.onRequestDelete(entry) },
                        )
                    }
                }
            }
            AddBookButton(
                enabled = !state.busy,
                onClick = {
                    selectedMode = ImportMode.MANAGED
                    addDialogVisible = true
                },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 20.dp, bottom = 20.dp),
            )
        }

        if (addDialogVisible) {
            AddBookDialog(
                selectedMode = selectedMode,
                busy = state.busy,
                onModeSelected = { mode -> selectedMode = mode },
                onPickFile = {
                    val mode = selectedMode
                    addDialogVisible = false
                    callbacks.onPickImport(mode)
                },
                onDismiss = { addDialogVisible = false },
            )
        }
        state.pendingDelete?.let { entry ->
            DeleteLibraryDialog(
                entry = entry,
                onConfirm = callbacks.onConfirmDelete,
                onCancel = callbacks.onCancelDelete,
            )
        }
        state.pendingRelink?.let { pending ->
            RelinkDialog(
                pending = pending,
                onConfirm = callbacks.onConfirmRelink,
                onCancel = callbacks.onCancelRelink,
            )
        }
    }
}

@Composable
private fun LibraryHeader() {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "ВАША БИБЛИОТЕКА",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = "Библиотека",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = "Книги, которые вы добавили в приложение.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Круглая акцентная кнопка «+» в правом нижнем углу. Размер 64dp делает её
 * заметной, а стандартная Button даёт тему, ripple, семантику и disabled.
 */
@Composable
private fun AddBookButton(
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .size(64.dp)
            .semantics { contentDescription = ADD_BUTTON_CONTENT_DESCRIPTION },
        shape = CircleShape,
        contentPadding = PaddingValues(0.dp),
    ) {
        Text(
            text = "+",
            style = MaterialTheme.typography.titleLarge,
        )
    }
}

/**
 * Форма добавления книги. Показывается только по нажатию на «+»; при
 * повторном открытии библиотека сбрасывает [selectedMode] на MANAGED.
 */
@Composable
private fun AddBookDialog(
    selectedMode: ImportMode,
    busy: Boolean,
    onModeSelected: (ImportMode) -> Unit,
    onPickFile: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = {
            Text(
                text = ADD_BOOK_DIALOG_TITLE,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = ADD_BOOK_DIALOG_HINT,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ImportModeChip(
                        title = MANAGED_TITLE,
                        selected = selectedMode == ImportMode.MANAGED,
                        onClick = { onModeSelected(ImportMode.MANAGED) },
                    )
                    ImportModeChip(
                        title = LINKED_TITLE,
                        selected = selectedMode == ImportMode.LINKED,
                        onClick = { onModeSelected(ImportMode.LINKED) },
                    )
                }
                Text(
                    text = when (selectedMode) {
                        ImportMode.MANAGED -> MANAGED_EXPLANATION
                        ImportMode.LINKED -> LINKED_EXPLANATION
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (busy) {
                    LoadingRow(
                        modifier = Modifier.testTag(LIBRARY_ADD_LOADING_TEST_TAG),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onPickFile,
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
                shape = CircleShape,
            ) {
                Text("Выбрать файл")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Отмена")
            }
        },
    )
}

@Composable
private fun ImportModeChip(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(title) },
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        shape = CircleShape,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = LocalAppTheme.current.buttonFillColor(),
        ),
    )
}

@Composable
private fun MessageBanner(
    message: String,
    onDismiss: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.error.copy(alpha = 0.35f),
        ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.End),
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
            ) {
                Text("Понятно")
            }
        }
    }
}

@Composable
private fun LoadingRow(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(20.dp),
            strokeWidth = 2.dp,
        )
        Text(
            text = "Загрузка…",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun EmptyLibraryCard() {
    GlassCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Библиотека пока пуста",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Добавьте первую книгу: сохраните копию внутри приложения или свяжите файл с устройства.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun LibraryEntryCard(
    entry: LibraryEntry,
    onOpen: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val progress = entry.progressFraction
        ?.takeIf { it.isFinite() }
        ?.coerceIn(0.0, 1.0)
    GlassCard(onClick = onOpen) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = entry.book.title.ifBlank { entry.source.displayName },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                SourceModeBadge(source = entry.source)
            }
            BookActionsButton(onRequestDelete = onRequestDelete)
        }
        Text(
            text = if (progress != null) {
                "Прочитано ${(progress * 100).roundToInt()}%"
            } else {
                "Прогресс не сохранён"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = if (progress != null) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        if (progress != null) {
            LinearProgressIndicator(
                progress = { progress.toFloat() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
        }
    }
}

/**
 * Кнопка «троеточие» с 48dp зоной нажатия и выпадающим меню действий.
 * Удаление здесь только запрашивает подтверждение у хоста; само меню
 * закрывается до вызова колбэка, чтобы не оставаться поверх диалога.
 */
@Composable
private fun BookActionsButton(
    onRequestDelete: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { menuExpanded = true },
            modifier = Modifier.size(48.dp),
        ) {
            Text(
                text = "⋮",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics {
                    contentDescription = BOOK_ACTIONS_CONTENT_DESCRIPTION
                },
            )
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
        ) {
            DropdownMenuItem(
                text = {
                    Text(
                        text = "Удалить",
                        color = MaterialTheme.colorScheme.error,
                    )
                },
                onClick = {
                    menuExpanded = false
                    onRequestDelete()
                },
                modifier = Modifier.testTag(LIBRARY_DELETE_MENU_ITEM_TEST_TAG),
            )
        }
    }
}

@Composable
private fun SourceModeBadge(source: SourceBinding) {
    val managed = source is SourceBinding.Managed
    val containerColor = if (managed) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = if (managed) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Text(
            text = if (managed) "Копия в библиотеке" else "Связанный файл",
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            maxLines = 1,
        )
    }
}

/**
 * Стеклянная карточка темы. Если задан [onClick], вся карточка становится
 * кнопкой с ролью Button; вложенная кнопка действий остаётся отдельной
 * интерактивной областью и не открывает книгу.
 */
@Composable
private fun GlassCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val glass = LocalAppTheme.current.glassColors()
    val shape = MaterialTheme.shapes.large
    val clickModifier = if (onClick != null) {
        Modifier.clickable(
            onClickLabel = BOOK_OPEN_ACTION_LABEL,
            role = Role.Button,
            onClick = onClick,
        )
    } else {
        Modifier
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                brush = Brush.verticalGradient(listOf(glass.fillTop, glass.fillBottom)),
                shape = shape,
            )
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(listOf(glass.strokeTop, glass.strokeBottom)),
                shape = shape,
            )
            .then(clickModifier)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
private fun DeleteLibraryDialog(
    entry: LibraryEntry,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val bookTitle = entry.book.title.ifBlank { entry.source.displayName }
    val explanation = when (entry.source) {
        is SourceBinding.Managed -> "Внутренняя копия будет удалена"
        is SourceBinding.Linked -> "Запись будет удалена; файл на устройстве останется"
    }
    AlertDialog(
        onDismissRequest = onCancel,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("Удалить из библиотеки?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = bookTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = explanation,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
            ) {
                Text("Удалить")
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text("Отмена")
            }
        },
    )
}

@Composable
private fun RelinkDialog(
    pending: PendingRelink,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("Это другая версия файла") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Прогресс и закладки текущей версии будут удалены.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (pending.candidate.format != pending.previousFormat) {
                    Text(
                        text = "Формат изменится: " +
                            "${formatDisplayName(pending.previousFormat)} → " +
                            formatDisplayName(pending.candidate.format),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Заменить")
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text("Отмена")
            }
        },
    )
}

/** Человеческое имя формата для предупреждения о смене версии. */
internal fun formatDisplayName(format: DocumentFormat): String = when (format) {
    DocumentFormat.PDF -> "PDF"
    DocumentFormat.EPUB -> "EPUB"
    DocumentFormat.FB2 -> "FB2"
    DocumentFormat.DOCX -> "DOCX"
    DocumentFormat.HTML -> "HTML"
    DocumentFormat.TXT -> "TXT"
    DocumentFormat.MD -> "Markdown"
}
