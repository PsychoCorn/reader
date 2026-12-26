package io.github.psychocorn.reader.feature.reader

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.ReaderTheme
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.model.TocEntry
import kotlin.math.roundToInt

/** Колбэки оболочки. Все действия приходят из UI и не зависят от формата. */
data class ReaderChromeCallbacks(
    val onGoBackward: () -> Unit = {},
    val onGoForward: () -> Unit = {},
    val onGoTo: (Locator) -> Unit = {},
    val onJumpToPage: (Int) -> Unit = {},
    val onThemeSelected: (ReaderTheme) -> Unit = {},
    val onTextScaleChange: (Float) -> Unit = {},
    val onClearSelection: () -> Unit = {},
    val onDismissExternalLink: () -> Unit = {},
    val onOpenDemo: (() -> Unit)? = null,
)

/**
 * Capability-driven оболочка. Она не рисует текст книги: область документа
 * занимает отдельный [android.widget.FrameLayout], в который binder встраивает
 * поверхность движка.
 */
@Composable
fun ReaderChrome(
    state: ReaderUiState,
    callbacks: ReaderChromeCallbacks,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
    ) {
        when (state) {
            ReaderUiState.Idle -> IdleChrome(callbacks)
            is ReaderUiState.Loading -> LoadingChrome(state)
            is ReaderUiState.Failed -> FailedChrome(state, callbacks)
            is ReaderUiState.Ready -> ReadyChrome(state, callbacks)
        }
    }
}

@Composable
private fun IdleChrome(callbacks: ReaderChromeCallbacks) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text("reader", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            "Каркас читалки готов к проверке контракта. " +
                "Реальные форматы и выбор файла в этот этап не входят.",
            style = MaterialTheme.typography.bodyMedium,
        )
        callbacks.onOpenDemo?.let { openDemo ->
            Spacer(Modifier.height(12.dp))
            Button(onClick = openDemo) {
                Text("Открыть демонстрационный документ")
            }
        }
    }
}

@Composable
private fun LoadingChrome(state: ReaderUiState.Loading) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator()
        Column {
            Text("Открытие документа", style = MaterialTheme.typography.titleMedium)
            Text(state.displayName, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun FailedChrome(state: ReaderUiState.Failed, callbacks: ReaderChromeCallbacks) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text("Не удалось открыть документ", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(failureMessage(state.reason), style = MaterialTheme.typography.bodyMedium)
        callbacks.onOpenDemo?.let { openDemo ->
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = openDemo) {
                Text("Открыть демонстрационный документ")
            }
        }
    }
}

@Composable
private fun ReadyChrome(state: ReaderUiState.Ready, callbacks: ReaderChromeCallbacks) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(
            text = state.title,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (state.document.authors.isNotEmpty()) {
            Text(
                text = state.document.authors.joinToString(", "),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(4.dp))
        ProgressInfo(state.progress)
        Spacer(Modifier.height(6.dp))
        ReadyControls(state, callbacks)
        state.selectedText?.let { selected ->
            NoticeCard(
                text = "Выделено: $selected",
                actionLabel = "Сбросить",
                onAction = callbacks.onClearSelection,
            )
        }
        state.pendingExternalLink?.let { link ->
            NoticeCard(
                text = "Внешняя ссылка (не открывается автоматически): $link",
                actionLabel = "Скрыть",
                onAction = callbacks.onDismissExternalLink,
            )
        }
    }
}

@Composable
private fun ProgressInfo(progress: ReadingProgress?) {
    when (progress) {
        is ReadingProgress.Pages -> {
            val total = progress.total.coerceAtLeast(0)
            val fraction = if (total == 0) 0f else progress.current.toFloat() / total
            Text("Страница ${progress.current} из $total", style = MaterialTheme.typography.bodySmall)
            LinearProgressIndicator(
                progress = { fraction.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
            )
        }

        is ReadingProgress.Fraction -> {
            val fraction = progress.value.coerceIn(0.0, 1.0)
            Text(
                "Прочитано ${(fraction * 100).roundToInt()}%",
                style = MaterialTheme.typography.bodySmall,
            )
            LinearProgressIndicator(
                progress = { fraction.toFloat() },
                modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
            )
        }

        null -> Text("Позиция уточняется…", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ReadyControls(state: ReaderUiState.Ready, callbacks: ReaderChromeCallbacks) {
    val actions = state.actions
    var tocVisible by remember { mutableStateOf(false) }
    var settingsVisible by remember { mutableStateOf(false) }
    var pageInput by remember { mutableStateOf("") }

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (actions.showStepNavigation) {
                OutlinedButton(
                    onClick = callbacks.onGoBackward,
                    enabled = actions.canGoBackward,
                    contentPadding = compactButtonPadding(),
                ) {
                    Text("Назад")
                }
                Button(
                    onClick = callbacks.onGoForward,
                    enabled = actions.canGoForward,
                    contentPadding = compactButtonPadding(),
                ) {
                    Text("Вперёд")
                }
            }
            if (actions.showToc) {
                OutlinedButton(
                    onClick = { tocVisible = true },
                    contentPadding = compactButtonPadding(),
                ) {
                    Text("Оглавление")
                }
            }
            if (actions.showSettings) {
                OutlinedButton(
                    onClick = { settingsVisible = !settingsVisible },
                    contentPadding = compactButtonPadding(),
                ) {
                    Text(if (settingsVisible) "Скрыть настройки" else "Настройки")
                }
            }
        }

        if (actions.showPageJump) {
            val pages = state.progress as? ReadingProgress.Pages
            if (pages != null && pages.total > 0) {
                val requestedPage = pageInput.toIntOrNull()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = pageInput,
                        onValueChange = { value -> pageInput = value.filter(Char::isDigit).take(6) },
                        label = { Text("Страница") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(150.dp),
                    )
                    Button(
                        onClick = {
                            requestedPage?.takeIf { it in 1..pages.total }?.let {
                                callbacks.onJumpToPage(it)
                            }
                        },
                        enabled = requestedPage != null && requestedPage in 1..pages.total,
                    ) {
                        Text("Перейти")
                    }
                }
            }
        }

        if (settingsVisible && actions.showSettings) {
            SettingsControls(state.preferences, state.actions, callbacks)
        }
    }

    if (tocVisible && actions.showToc) {
        TocDialog(
            entries = state.document.toc,
            onDismiss = { tocVisible = false },
            onSelect = { target ->
                tocVisible = false
                callbacks.onGoTo(target)
            },
        )
    }
}

@Composable
private fun SettingsControls(
    preferences: RenderPreferences,
    actions: ReaderActions,
    callbacks: ReaderChromeCallbacks,
) {
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        if (actions.showTheme) {
            Text("Тема", style = MaterialTheme.typography.labelMedium)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ReaderTheme.entries.forEach { theme ->
                    FilterChip(
                        selected = preferences.theme == theme,
                        onClick = { callbacks.onThemeSelected(theme) },
                        label = { Text(themeLabel(theme)) },
                    )
                }
            }
        }
        if (actions.showTextSize) {
            val step = (preferences.textScale * 10f).roundToInt().coerceIn(MIN_TEXT_STEP, MAX_TEXT_STEP)
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Размер текста: ${(preferences.textScale * 100).roundToInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(
                    onClick = { callbacks.onTextScaleChange((step - 1).coerceAtLeast(MIN_TEXT_STEP) / 10f) },
                    enabled = step > MIN_TEXT_STEP,
                    contentPadding = compactButtonPadding(),
                ) {
                    Text("A−")
                }
                OutlinedButton(
                    onClick = { callbacks.onTextScaleChange((step + 1).coerceAtMost(MAX_TEXT_STEP) / 10f) },
                    enabled = step < MAX_TEXT_STEP,
                    contentPadding = compactButtonPadding(),
                ) {
                    Text("A+")
                }
            }
        }
    }
}

@Composable
private fun NoticeCard(text: String, actionLabel: String, onAction: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.small,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
private fun TocDialog(
    entries: List<TocEntry>,
    onDismiss: () -> Unit,
    onSelect: (Locator) -> Unit,
) {
    val rows = remember(entries) { flattenToc(entries) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Оглавление") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(rows) { row ->
                    TextButton(
                        onClick = { onSelect(row.entry.target) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (row.depth * 16).dp),
                    ) {
                        Text(
                            text = row.entry.title,
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Закрыть")
            }
        },
    )
}

@Composable
private fun compactButtonPadding() = androidx.compose.foundation.layout.PaddingValues(
    horizontal = 12.dp,
    vertical = 6.dp,
)

private fun themeLabel(theme: ReaderTheme): String = when (theme) {
    ReaderTheme.SYSTEM -> "Системная"
    ReaderTheme.LIGHT -> "Светлая"
    ReaderTheme.SEPIA -> "Сепия"
    ReaderTheme.DARK -> "Тёмная"
}

private data class TocRow(val entry: TocEntry, val depth: Int)

private fun flattenToc(entries: List<TocEntry>, depth: Int = 0): List<TocRow> = buildList {
    entries.forEach { entry ->
        add(TocRow(entry, depth))
        addAll(flattenToc(entry.children, depth + 1))
    }
}

private const val MIN_TEXT_STEP = 5
private const val MAX_TEXT_STEP = 25
