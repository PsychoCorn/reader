package io.github.psychocorn.reader.feature.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.psychocorn.reader.design.AppBackgroundId
import io.github.psychocorn.reader.design.AppFontId
import io.github.psychocorn.reader.design.AppThemeAccents
import io.github.psychocorn.reader.design.AppThemeId
import io.github.psychocorn.reader.design.AppThemeLimits
import io.github.psychocorn.reader.design.AppThemeState
import io.github.psychocorn.reader.design.ReaderDesignTheme
import io.github.psychocorn.reader.design.LocalAppTheme
import io.github.psychocorn.reader.design.buttonFillColor
import io.github.psychocorn.reader.design.glassColors
import io.github.psychocorn.reader.core.library.model.Bookmark
import io.github.psychocorn.reader.core.library.model.BookmarkId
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
    /** Пользователь подтвердил переход по внешней ссылке или открытие другого файла. */
    val onOpenExternalLink: (url: String, baseUri: String?) -> Unit = { _, _ -> },
    val onDismissLinkMessage: () -> Unit = {},
    val onAcceptExternalOpen: () -> Unit = {},
    val onDeclineExternalOpen: () -> Unit = {},
    val onOpenDocument: (() -> Unit)? = null,
    /** Переход к экрану библиотеки; null в изолированном каркасе без библиотеки. */
    val onOpenLibrary: (() -> Unit)? = null,
    // Закладки текущего документа.
    val onAddBookmark: (String) -> Unit = {},
    val onUpdateBookmarkComment: (BookmarkId, String) -> Unit = { _, _ -> },
    val onDeleteBookmark: (BookmarkId) -> Unit = {},
    val onJumpToBookmark: (Bookmark) -> Unit = {},
    val onDismissBookmarkMessage: () -> Unit = {},
    // Оформление оболочки, а не документа.
    val onAppThemeSelected: (AppThemeId) -> Unit = {},
    val onGlassTintChanged: (Float?) -> Unit = {},
    val onButtonTintChanged: (Float?) -> Unit = {},
    val onAccentChanged: (Color?) -> Unit = {},
    val onFontFamilySelected: (AppFontId?) -> Unit = {},
    val onFontScaleChanged: (Float?) -> Unit = {},
    val onResetTypography: () -> Unit = {},
    val onBackgroundSelected: (AppBackgroundId?) -> Unit = {},
    val onResetDesign: () -> Unit = {},
    // Сворачиваемое меню.
    val onMenuToggle: () -> Unit = {},
    val onMenuOutsideTap: () -> Unit = {},
    val onMenuInteraction: () -> Unit = {},
    val onMenuHoldChanged: (Boolean) -> Unit = {},
    val onMenuAutoHideChanged: (Long) -> Unit = {},
    /** Сообщает хосту, когда он должен занять полный экран или сжаться до кнопки. */
    val onMenuLayoutExpandedChanged: (Boolean) -> Unit = {},
)

/**
 * Capability-driven оболочка в стиле обновлённого в iOS 27 Liquid Glass.
 *
 * Она не рисует текст книги: область документа занимает отдельный
 * [android.widget.FrameLayout], в который binder встраивает поверхность
 * движка. Визуальный язык оболочки (стеклянная панель, крупные скругления,
 * шрифт, фон) задаётся [themeState] и не влияет на тему документа, которую
 * движок получает через `RenderPreferences`.
 *
 * При [menuExpanded] == false на экране остаётся только круглая кнопка в
 * верхнем углу — она раскрывает меню обратно. Раскрытие и сворачивание
 * анимированы; касание прозрачной области вне панели вызывает
 * [ReaderChromeCallbacks.onMenuOutsideTap].
 */
@Composable
fun ReaderChrome(
    state: ReaderUiState,
    callbacks: ReaderChromeCallbacks,
    themeState: AppThemeState = AppThemeState.default(),
    menuExpanded: Boolean = true,
    menuAutoHideMillis: Long = ReaderMenuSettings.DEFAULT_AUTO_HIDE_MILLIS,
    bookmarks: List<Bookmark> = emptyList(),
    bookmarkMessage: String? = null,
    linkMessage: String? = null,
    externalOpenPrompt: ExternalOpenPrompt? = null,
    modifier: Modifier = Modifier,
) {
    ReaderDesignTheme(themeState) {
        var designDialogVisible by remember { mutableStateOf(false) }
        val menuVisibility = remember { MutableTransitionState(menuExpanded) }
        LaunchedEffect(menuExpanded) {
            menuVisibility.targetState = menuExpanded
        }
        // Во время exit-анимации кнопка и хост ещё остаются в раскрытой
        // раскладке: иначе кнопка, потеряв fillMaxWidth, прыгает в левый
        // угол, пока панель ещё анимированно исчезает.
        val menuLayoutExpanded = menuExpanded || menuVisibility.currentState
        LaunchedEffect(menuLayoutExpanded) {
            callbacks.onMenuLayoutExpandedChanged(menuLayoutExpanded)
        }
        val interactiveCallbacks = callbacks.withMenuInteraction()
        val openDesign = {
            callbacks.onMenuInteraction()
            designDialogVisible = true
        }
        val scrimInteraction = remember { MutableInteractionSource() }

        DisposableEffect(designDialogVisible) {
            // Ключ обязательно сохранить в локальной val: onDispose читает
            // состояние уже после recomposition, и проверка по live-значению
            // не вызвала бы освобождение при закрытии диалога.
            val visible = designDialogVisible
            if (visible) callbacks.onMenuHoldChanged(true)
            onDispose {
                if (visible) callbacks.onMenuHoldChanged(false)
            }
        }
        val linkPromptVisible = (state as? ReaderUiState.Ready)?.pendingExternalLink != null
        DisposableEffect(linkPromptVisible) {
            val held = linkPromptVisible
            if (held) callbacks.onMenuHoldChanged(true)
            onDispose {
                if (held) callbacks.onMenuHoldChanged(false)
            }
        }
        val externalPromptVisible = externalOpenPrompt != null
        DisposableEffect(externalPromptVisible) {
            val held = externalPromptVisible
            if (held) callbacks.onMenuHoldChanged(true)
            onDispose {
                if (held) callbacks.onMenuHoldChanged(false)
            }
        }

        Box(
            modifier = modifier
                .then(
                    if (menuLayoutExpanded) {
                        Modifier.fillMaxSize()
                    } else {
                        Modifier.wrapContentWidth(Alignment.End)
                    },
                ),
        ) {
            if (menuExpanded) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .clickable(
                            interactionSource = scrimInteraction,
                            indication = null,
                            onClick = callbacks.onMenuOutsideTap,
                        )
                        .semantics { contentDescription = "Скрыть меню снаружи" },
                )
            }
            Column(
                modifier = Modifier
                    .then(
                        if (menuLayoutExpanded) {
                            Modifier.fillMaxWidth()
                        } else {
                            Modifier.wrapContentWidth(Alignment.End)
                        },
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                AnimatedVisibility(
                    visibleState = menuVisibility,
                    enter = fadeIn(tween(180)) +
                        expandVertically(tween(240), expandFrom = Alignment.Top) +
                        scaleIn(
                            animationSpec = tween(240),
                            initialScale = 0.94f,
                            transformOrigin = TransformOrigin(1f, 0f),
                        ),
                    exit = fadeOut(tween(140)) +
                        shrinkVertically(tween(200), shrinkTowards = Alignment.Top) +
                        scaleOut(
                            animationSpec = tween(200),
                            targetScale = 0.96f,
                            transformOrigin = TransformOrigin(1f, 0f),
                        ),
                ) {
                    GlassPanel(
                        modifier = Modifier
                            .pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        awaitPointerEvent(PointerEventPass.Initial)
                                        callbacks.onMenuInteraction()
                                    }
                                }
                            },
                    ) {
                        when (state) {
                            ReaderUiState.Idle -> IdleChrome(interactiveCallbacks, openDesign)
                            is ReaderUiState.Loading -> LoadingChrome(state)
                            is ReaderUiState.Failed -> FailedChrome(state, interactiveCallbacks, openDesign)
                            is ReaderUiState.Ready -> ReadyChrome(
                                state = state,
                                callbacks = interactiveCallbacks,
                                onOpenDesign = openDesign,
                                bookmarks = bookmarks,
                                bookmarkMessage = bookmarkMessage,
                            )
                        }
                    }
                }
            }
            // В раскрытом меню кнопки нет: оно занимает верхнюю часть экрана
            // без пустой полосы над панелью, а сворачивается касанием снаружи
            // или таймером. Круглая кнопка — прямой потомок корня и появляется
            // только после exit-анимации, когда меню уже свёрнуто.
            AnimatedVisibility(
                visible = !menuLayoutExpanded,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 8.dp, end = 10.dp, bottom = 8.dp),
                enter = fadeIn(tween(180)) +
                    scaleIn(
                        animationSpec = tween(180),
                        initialScale = 0.8f,
                        transformOrigin = TransformOrigin(1f, 0f),
                    ),
                exit = fadeOut(tween(100)) +
                    scaleOut(
                        animationSpec = tween(100),
                        targetScale = 0.8f,
                        transformOrigin = TransformOrigin(1f, 0f),
                    ),
            ) {
                MenuCornerButton(
                    onClick = {
                        callbacks.onMenuInteraction()
                        callbacks.onMenuToggle()
                    },
                )
            }
        }

        if (designDialogVisible) {
            DesignSettingsDialog(
                themeState = themeState,
                menuAutoHideMillis = menuAutoHideMillis,
                callbacks = interactiveCallbacks,
                onDismiss = { designDialogVisible = false },
            )
        }
        externalOpenPrompt?.let { prompt ->
            ExternalOpenDialog(
                prompt = prompt,
                onAdd = callbacks.onAcceptExternalOpen,
                onDecline = callbacks.onDeclineExternalOpen,
            )
        }
        // Диалог ссылки живёт на верхнем уровне оболочки, а не внутри
        // ReadyChrome: при свёрнутом меню содержимое панели не композируется,
        // и подтверждение перехода должно появляться сразу после клика.
        val pendingLink = (state as? ReaderUiState.Ready)?.pendingExternalLink
        if (pendingLink != null) {
            PendingLinkDialog(
                url = pendingLink,
                baseUri = (state as ReaderUiState.Ready).pendingExternalLinkBase,
                onStay = interactiveCallbacks.onDismissExternalLink,
                onOpen = interactiveCallbacks.onOpenExternalLink,
            )
        }
        linkMessage?.let { message ->
            LinkErrorDialog(
                message = message,
                onDismiss = interactiveCallbacks.onDismissLinkMessage,
            )
        }
    }
}

/** Любое действие в меню считается взаимодействием и перезапускает таймер. */
private fun ReaderChromeCallbacks.withMenuInteraction(): ReaderChromeCallbacks = copy(
    onGoBackward = { onMenuInteraction(); onGoBackward() },
    onGoForward = { onMenuInteraction(); onGoForward() },
    onGoTo = { target -> onMenuInteraction(); onGoTo(target) },
    onJumpToPage = { page -> onMenuInteraction(); onJumpToPage(page) },
    onThemeSelected = { theme -> onMenuInteraction(); onThemeSelected(theme) },
    onTextScaleChange = { scale -> onMenuInteraction(); onTextScaleChange(scale) },
    onClearSelection = { onMenuInteraction(); onClearSelection() },
    onDismissExternalLink = { onMenuInteraction(); onDismissExternalLink() },
    onOpenExternalLink = { url, base ->
        onMenuInteraction()
        onOpenExternalLink(url, base)
    },
    onDismissLinkMessage = { onMenuInteraction(); onDismissLinkMessage() },
    onAcceptExternalOpen = { onMenuInteraction(); onAcceptExternalOpen() },
    onDeclineExternalOpen = { onMenuInteraction(); onDeclineExternalOpen() },
    onOpenDocument = onOpenDocument?.let { action ->
        {
            onMenuInteraction()
            action()
        }
    },
    onOpenLibrary = onOpenLibrary?.let { action ->
        {
            onMenuInteraction()
            action()
        }
    },
    onAddBookmark = { comment -> onMenuInteraction(); onAddBookmark(comment) },
    onUpdateBookmarkComment = { id, comment -> onMenuInteraction(); onUpdateBookmarkComment(id, comment) },
    onDeleteBookmark = { id -> onMenuInteraction(); onDeleteBookmark(id) },
    onJumpToBookmark = { bookmark -> onMenuInteraction(); onJumpToBookmark(bookmark) },
    onDismissBookmarkMessage = { onMenuInteraction(); onDismissBookmarkMessage() },
    onAppThemeSelected = { id -> onMenuInteraction(); onAppThemeSelected(id) },
    onGlassTintChanged = { value -> onMenuInteraction(); onGlassTintChanged(value) },
    onButtonTintChanged = { value -> onMenuInteraction(); onButtonTintChanged(value) },
    onAccentChanged = { color -> onMenuInteraction(); onAccentChanged(color) },
    onFontFamilySelected = { id -> onMenuInteraction(); onFontFamilySelected(id) },
    onFontScaleChanged = { value -> onMenuInteraction(); onFontScaleChanged(value) },
    onResetTypography = { onMenuInteraction(); onResetTypography() },
    onBackgroundSelected = { id -> onMenuInteraction(); onBackgroundSelected(id) },
    onResetDesign = { onMenuInteraction(); onResetDesign() },
    onMenuAutoHideChanged = { value -> onMenuInteraction(); onMenuAutoHideChanged(value) },
)

/** Круглая стеклянная кнопка в верхнем углу; показывается только у свёрнутого меню. */
@Composable
private fun MenuCornerButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val theme = LocalAppTheme.current
    val glass = remember(theme) { theme.glassColors() }
    val fill = remember(theme) { theme.buttonFillColor() }
    val interaction = remember { MutableInteractionSource() }
    val shape = CircleShape
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(shape)
            .background(fill, shape)
            .border(
                BorderStroke(1.dp, Brush.verticalGradient(listOf(glass.strokeTop, glass.strokeBottom))),
                shape,
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .semantics {
                contentDescription = "Открыть меню"
            }
            .padding(13.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier.fillMaxSize(),
        ) {
            val color = theme.colors.onSurface
            val stroke = 2.2.dp.toPx()
            drawLine(
                color = color,
                start = Offset(size.width * 0.16f, size.height * 0.36f),
                end = Offset(size.width * 0.5f, size.height * 0.66f),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = color,
                start = Offset(size.width * 0.5f, size.height * 0.66f),
                end = Offset(size.width * 0.84f, size.height * 0.36f),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

/**
 * Плавающая стеклянная панель. Это Compose-аппроксимация Liquid Glass:
 * полупрозрачный градиент, мягкий цветовой отсвет, световой контур и тень.
 * Настоящее преломление фона требует отдельного backdrop-слоя и пока не
 * реализовано.
 */
@Composable
private fun GlassPanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val theme = LocalAppTheme.current
    val glass = remember(theme) { theme.glassColors() }
    val shape = MaterialTheme.shapes.extraLarge
    val fill = Brush.verticalGradient(listOf(glass.fillTop, glass.fillBottom))
    val glow = Brush.linearGradient(
        colors = listOf(
            theme.colors.backgroundGlow.copy(alpha = if (theme.isDark) 0.24f else 0.42f),
            Color.Transparent,
        ),
        start = Offset.Zero,
        end = Offset(900f, 280f),
    )
    val sheen = Brush.verticalGradient(
        colors = listOf(glass.highlight, Color.Transparent),
        startY = 0f,
        endY = 190f,
    )
    val stroke = Brush.verticalGradient(listOf(glass.strokeTop, glass.strokeBottom))

    Column(
        modifier = modifier
            .fillMaxWidth()
            // Закруглённые background-слои вместо shadow+clip: на некоторых
            // устройствах тень поверх полупрозрачной заливки даёт светлый
            // прямоугольный подслой, а форма фона не должна зависеть от клипа.
            .background(fill, shape)
            .background(glow, shape)
            .background(sheen, shape)
            .border(BorderStroke(1.dp, stroke), shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        content = content,
    )
}

@Composable
private fun IdleChrome(callbacks: ReaderChromeCallbacks, onOpenDesign: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "reader",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            callbacks.onOpenLibrary?.let { openLibrary ->
                GlassOutlinedButton(
                    onClick = openLibrary,
                    contentPadding = compactButtonPadding(),
                ) {
                    Text("Библиотека")
                }
            }
            GlassOutlinedButton(
                onClick = onOpenDesign,
                contentPadding = compactButtonPadding(),
            ) {
                Text("Оформление")
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "Откройте библиотеку, чтобы добавить книгу: PDF, EPUB, FB2, DOCX, " +
                "HTML, TXT или Markdown. Файл можно сохранить копией в библиотеке " +
                "или связать с ним; чтение работает офлайн.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        callbacks.onOpenDocument?.let { openDocument ->
            Spacer(Modifier.height(12.dp))
            Button(onClick = openDocument) {
                Text("Открыть файл")
            }
        }
    }
}

@Composable
private fun LoadingChrome(state: ReaderUiState.Loading) {
    Row(
        modifier = Modifier.fillMaxWidth(),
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
private fun FailedChrome(
    state: ReaderUiState.Failed,
    callbacks: ReaderChromeCallbacks,
    onOpenDesign: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "Не удалось открыть документ",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            callbacks.onOpenLibrary?.let { openLibrary ->
                GlassOutlinedButton(
                    onClick = openLibrary,
                    contentPadding = compactButtonPadding(),
                ) {
                    Text("Библиотека")
                }
            }
            GlassOutlinedButton(
                onClick = onOpenDesign,
                contentPadding = compactButtonPadding(),
            ) {
                Text("Оформление")
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(failureMessage(state.reason), style = MaterialTheme.typography.bodyMedium)
        callbacks.onOpenDocument?.let { openDocument ->
            Spacer(Modifier.height(12.dp))
            GlassOutlinedButton(
                onClick = openDocument,
                contentPadding = compactButtonPadding(),
            ) {
                Text("Открыть другой файл")
            }
        }
    }
}

@Composable
private fun ReadyChrome(
    state: ReaderUiState.Ready,
    callbacks: ReaderChromeCallbacks,
    onOpenDesign: () -> Unit,
    bookmarks: List<Bookmark>,
    bookmarkMessage: String?,
) {
    Column(Modifier.fillMaxWidth()) {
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
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(4.dp))
        ProgressInfo(state.progress)
        Spacer(Modifier.height(6.dp))
        ReadyControls(state, callbacks, onOpenDesign, bookmarks)
        bookmarkMessage?.let { message ->
            NoticeCard(
                text = message,
                actionLabel = "Понятно",
                onAction = callbacks.onDismissBookmarkMessage,
            )
        }
        state.selectedText?.let { selected ->
            NoticeCard(
                text = "Выделено: $selected",
                actionLabel = "Сбросить",
                onAction = callbacks.onClearSelection,
            )
        }
    }
}

@Composable
private fun PendingLinkDialog(
    url: String,
    baseUri: String?,
    onStay: () -> Unit,
    onOpen: (String, String?) -> Unit,
) {
    val isWebsite = url.startsWith("http://", ignoreCase = true) ||
        url.startsWith("https://", ignoreCase = true)
    AlertDialog(
        onDismissRequest = onStay,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(if (isWebsite) "Переход на внешний сайт" else "Открыть другой файл") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (isWebsite) {
                        "Это ссылка на внешний ресурс. Она откроется в браузере по умолчанию, " +
                            "а если он не выбран — появится выбор приложения."
                    } else {
                        "Это ссылка на другой файл. Он откроется в подходящем приложении, " +
                            "а если оно не выбрано — появится выбор приложения."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onOpen(url, baseUri) }) {
                Text(if (isWebsite) "Перейти" else "Открыть")
            }
        },
        dismissButton = {
            TextButton(onClick = onStay) {
                Text("Остаться")
            }
        },
    )
}

@Composable
private fun ExternalOpenDialog(
    prompt: ExternalOpenPrompt,
    onAdd: () -> Unit,
    onDecline: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDecline,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("Добавить файл в библиотеку?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = prompt.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Этого файла ещё нет в библиотеке. Добавьте его, чтобы сохранять " +
                        "позицию чтения, настройки и закладки. Если не добавлять, файл откроется " +
                        "только для просмотра и ничего не сохранится.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onAdd) {
                Text("Добавить в библиотеку")
            }
        },
        dismissButton = {
            TextButton(onClick = onDecline) {
                Text("Не добавлять")
            }
        },
    )
}

@Composable
private fun LinkErrorDialog(
    message: String,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("Ссылка не открылась") },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Понятно")
            }
        },
    )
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
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                gapSize = 0.dp,
                drawStopIndicator = {},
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
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
        }

        null -> Text("Позиция уточняется…", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ReadyControls(
    state: ReaderUiState.Ready,
    callbacks: ReaderChromeCallbacks,
    onOpenDesign: () -> Unit,
    bookmarks: List<Bookmark>,
) {
    val actions = state.actions
    var tocVisible by remember { mutableStateOf(false) }
    var settingsVisible by remember { mutableStateOf(false) }
    var bookmarksVisible by remember { mutableStateOf(false) }
    var pageInput by remember { mutableStateOf("") }

    val menuShouldStayOpen = tocVisible || bookmarksVisible ||
        (settingsVisible && actions.showSettings)
    DisposableEffect(menuShouldStayOpen) {
        val held = menuShouldStayOpen
        if (held) callbacks.onMenuHoldChanged(true)
        onDispose {
            if (held) callbacks.onMenuHoldChanged(false)
        }
    }

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (actions.showStepNavigation) {
                GlassOutlinedButton(
                    onClick = callbacks.onGoBackward,
                    enabled = actions.canGoBackward,
                    contentPadding = compactButtonPadding(),
                    modifier = Modifier.semantics { contentDescription = "Назад" },
                ) {
                    Text("<")
                }
                Button(
                    onClick = callbacks.onGoForward,
                    enabled = actions.canGoForward,
                    contentPadding = compactButtonPadding(),
                    modifier = Modifier.semantics { contentDescription = "Вперёд" },
                ) {
                    Text(">")
                }
            }
            if (actions.showToc) {
                GlassOutlinedButton(
                    onClick = {
                        callbacks.onMenuInteraction()
                        tocVisible = true
                    },
                    contentPadding = compactButtonPadding(),
                ) {
                    Text("Оглавление")
                }
            }
            if (actions.showSettings) {
                GlassOutlinedButton(
                    onClick = {
                        callbacks.onMenuInteraction()
                        settingsVisible = !settingsVisible
                    },
                    contentPadding = compactButtonPadding(),
                ) {
                    Text(if (settingsVisible) "Скрыть настройки" else "Настройки")
                }
            }
            if (state.bookmarksAvailable) {
                GlassOutlinedButton(
                    onClick = {
                        callbacks.onMenuInteraction()
                        bookmarksVisible = true
                    },
                    contentPadding = compactButtonPadding(),
                ) {
                    Text("Закладки")
                }
            }
            callbacks.onOpenLibrary?.let { openLibrary ->
                GlassOutlinedButton(
                    onClick = openLibrary,
                    contentPadding = compactButtonPadding(),
                ) {
                    Text("Библиотека")
                }
            }
            GlassOutlinedButton(
                onClick = onOpenDesign,
                contentPadding = compactButtonPadding(),
            ) {
                Text("Оформление")
            }
            callbacks.onOpenDocument?.let { openDocument ->
                GlassOutlinedButton(
                    onClick = openDocument,
                    contentPadding = compactButtonPadding(),
                ) {
                    Text("Открыть файл")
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
                        onValueChange = { value ->
                            callbacks.onMenuInteraction()
                            pageInput = value.filter(Char::isDigit).take(6)
                        },
                        label = { Text("Страница") },
                        singleLine = true,
                        shape = MaterialTheme.shapes.medium,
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

    if (bookmarksVisible && state.bookmarksAvailable) {
        BookmarksDialog(
            bookmarks = bookmarks,
            selectedText = state.selectedText,
            hasSelectionRange = state.selectionStart != null && state.selectionEnd != null &&
                state.selectionStart.documentId == state.selectionEnd.documentId,
            callbacks = callbacks,
            onDismiss = { bookmarksVisible = false },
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
            Text("Тема документа", style = MaterialTheme.typography.labelMedium)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ReaderTheme.entries.forEach { theme ->
                    FilterChip(
                        selected = preferences.theme == theme,
                        onClick = { callbacks.onThemeSelected(theme) },
                        label = { Text(themeLabel(theme)) },
                        shape = CircleShape,
                        colors = glassFilterChipColors(),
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
                GlassOutlinedButton(
                    onClick = { callbacks.onTextScaleChange((step - 1).coerceAtLeast(MIN_TEXT_STEP) / 10f) },
                    enabled = step > MIN_TEXT_STEP,
                    contentPadding = compactButtonPadding(),
                ) {
                    Text("A−")
                }
                GlassOutlinedButton(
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
private fun DesignSettingsDialog(
    themeState: AppThemeState,
    menuAutoHideMillis: Long,
    callbacks: ReaderChromeCallbacks,
    onDismiss: () -> Unit,
) {
    val theme = themeState.effectiveTheme
    val baseTheme = themeState.selectedTheme
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("Оформление") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                SectionLabel("Тема приложения")
                OptionRow {
                    themeState.themes.forEach { item ->
                        FilterChip(
                            selected = item.id == themeState.selectedThemeId,
                            onClick = { callbacks.onAppThemeSelected(item.id) },
                            label = { Text(item.displayName) },
                            shape = CircleShape,
                            colors = glassFilterChipColors(),
                        )
                    }
                }

                SectionLabel("Стекло меню: ${(theme.glassTint * 100).roundToInt()}% тонировки")
                Text(
                    "Плотность стеклянной панели под кнопками и текстом меню.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Slider(
                    value = theme.glassTint,
                    onValueChange = { callbacks.onGlassTintChanged(it) },
                    valueRange = 0f..1f,
                    steps = 19,
                    modifier = Modifier.semantics { contentDescription = "Тонировка стекла" },
                )
                if (themeState.glassTintOverride != null) {
                    ResetRowButton("Вернуть стекло темы") { callbacks.onGlassTintChanged(null) }
                }

                SectionLabel("Кнопки меню: ${(theme.buttonTint * 100).roundToInt()}% тонировки")
                Text(
                    "Фон контурных кнопок, переключателей и круглой кнопки-шеврона; акцентные кнопки остаются акцентными.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Slider(
                    value = theme.buttonTint,
                    onValueChange = { callbacks.onButtonTintChanged(it) },
                    valueRange = 0f..1f,
                    steps = 19,
                    modifier = Modifier.semantics { contentDescription = "Тонировка кнопок" },
                )
                if (themeState.buttonTintOverride != null) {
                    ResetRowButton("Вернуть кнопки темы") { callbacks.onButtonTintChanged(null) }
                }

                SectionLabel("Акцент")
                OptionRow {
                    AppThemeAccents.options.forEach { option ->
                        FilterChip(
                            selected = theme.colors.accent == option.color,
                            onClick = { callbacks.onAccentChanged(option.color) },
                            label = { Text(option.displayName) },
                            shape = CircleShape,
                            colors = glassFilterChipColors(),
                            leadingIcon = {
                                Box(
                                    Modifier
                                        .size(12.dp)
                                        .clip(CircleShape)
                                        .background(option.color),
                                )
                            },
                        )
                    }
                }
                if (themeState.accentOverride != null) {
                    ResetRowButton("Вернуть акцент темы") { callbacks.onAccentChanged(null) }
                }

                SectionLabel("Шрифт оболочки")
                OptionRow {
                    themeState.fonts.forEach { font ->
                        FilterChip(
                            selected = theme.fontFamilyId == font.id,
                            onClick = { callbacks.onFontFamilySelected(font.id) },
                            label = { Text(font.displayName) },
                            shape = CircleShape,
                            colors = glassFilterChipColors(),
                        )
                    }
                }
                Text(
                    "Масштаб шрифта: ${(theme.fontScale * 100).roundToInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 6.dp),
                )
                Slider(
                    value = theme.fontScale,
                    onValueChange = { callbacks.onFontScaleChanged(it) },
                    valueRange = AppThemeLimits.MIN_UI_FONT_SCALE..AppThemeLimits.MAX_UI_FONT_SCALE,
                    steps = 7,
                    modifier = Modifier.semantics { contentDescription = "Масштаб шрифта" },
                )
                if (themeState.fontFamilyOverride != null || themeState.fontScaleOverride != null) {
                    ResetRowButton("Сбросить шрифт и масштаб") { callbacks.onResetTypography() }
                }

                SectionLabel("Фон")
                OptionRow {
                    themeState.backgrounds
                        .filter { it.isDark == baseTheme.isDark }
                        .forEach { option ->
                            val selectedByTheme = themeState.backgroundOverrideId == null &&
                                theme.colors.backgroundTop == option.top &&
                                theme.colors.backgroundBottom == option.bottom
                            val selected = themeState.backgroundOverrideId == option.id || selectedByTheme
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    callbacks.onBackgroundSelected(
                                        if (themeState.backgroundOverrideId == option.id) null else option.id,
                                    )
                                },
                                label = { Text(option.displayName) },
                                shape = CircleShape,
                                colors = glassFilterChipColors(),
                            )
                        }
                }
                if (themeState.backgroundOverrideId != null) {
                    ResetRowButton("Вернуть фон темы") { callbacks.onBackgroundSelected(null) }
                }

                SectionLabel("Автоскрытие меню")
                Text(
                    "После бездействия; касание вне панели скрывает меню сразу.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OptionRow {
                    ReaderMenuSettings.autoHideOptions.forEach { option ->
                        FilterChip(
                            selected = menuAutoHideMillis == option.millis,
                            onClick = { callbacks.onMenuAutoHideChanged(option.millis) },
                            label = { Text(option.label) },
                            shape = CircleShape,
                            colors = glassFilterChipColors(),
                        )
                    }
                }

                ResetRowButton("Сбросить оформление") { callbacks.onResetDesign() }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Готово")
            }
        },
    )
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
    )
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun OptionRow(content: @Composable () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        content()
    }
}

@Composable
private fun ResetRowButton(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        contentPadding = compactButtonPadding(),
    ) {
        Text(label)
    }
}

@Composable
private fun NoticeCard(text: String, actionLabel: String, onAction: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.medium,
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
        shape = MaterialTheme.shapes.extraLarge,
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
private fun BookmarksDialog(
    bookmarks: List<Bookmark>,
    selectedText: String?,
    hasSelectionRange: Boolean,
    callbacks: ReaderChromeCallbacks,
    onDismiss: () -> Unit,
) {
    var newComment by remember { mutableStateOf("") }
    var editingId by remember { mutableStateOf<BookmarkId?>(null) }
    var editingComment by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("Закладки") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (!selectedText.isNullOrBlank()) {
                    Text(
                        text = "Выделено: $selectedText",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (hasSelectionRange) {
                            "Диапазон выделения будет сохранён."
                        } else {
                            "Точный диапазон для этого формата недоступен — " +
                                "закладка сохранит текущую позицию и цитату."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedTextField(
                    value = newComment,
                    onValueChange = {
                        callbacks.onMenuInteraction()
                        newComment = it
                    },
                    label = { Text("Комментарий к закладке") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
                Button(
                    onClick = {
                        callbacks.onAddBookmark(newComment)
                        newComment = ""
                    },
                    modifier = Modifier.padding(top = 6.dp),
                ) {
                    Text("Добавить закладку")
                }
                Spacer(Modifier.height(8.dp))
                if (bookmarks.isEmpty()) {
                    Text(
                        "Закладок пока нет",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                bookmarks.forEach { bookmark ->
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Column(Modifier.fillMaxWidth().padding(8.dp)) {
                            bookmark.quote?.let { quote ->
                                Text(
                                    "«$quote»",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (editingId == bookmark.id) {
                                OutlinedTextField(
                                    value = editingComment,
                                    onValueChange = { editingComment = it },
                                    label = { Text("Комментарий") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    TextButton(onClick = {
                                        callbacks.onUpdateBookmarkComment(bookmark.id, editingComment)
                                        editingId = null
                                    }) {
                                        Text("Сохранить")
                                    }
                                    TextButton(onClick = { editingId = null }) {
                                        Text("Отмена")
                                    }
                                }
                            } else {
                                Text(
                                    bookmark.comment.ifBlank { "Без комментария" },
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TextButton(onClick = {
                                        callbacks.onJumpToBookmark(bookmark)
                                        onDismiss()
                                    }) {
                                        Text("Перейти")
                                    }
                                    TextButton(onClick = {
                                        editingId = bookmark.id
                                        editingComment = bookmark.comment
                                    }) {
                                        Text("Изменить комментарий")
                                    }
                                    TextButton(onClick = {
                                        callbacks.onDeleteBookmark(bookmark.id)
                                    }) {
                                        Text("Удалить")
                                    }
                                }
                            }
                        }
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
private fun compactButtonPadding() = PaddingValues(
    horizontal = 12.dp,
    vertical = 6.dp,
)

/**
 * Контурная кнопка оболочки с фоном из отдельной тонировки кнопок.
 *
 * Material3 по умолчанию делает фон `OutlinedButton` прозрачным; поверх
 * полупрозрачной панели меню тогда просвечивает текст документа. Здесь фон
 * берётся из [buttonFillColor], а заполненные акцентные `Button` остаются
 * акцентными и не зависят от этой настройки.
 */
@Composable
private fun GlassOutlinedButton(
    onClick: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val fill = LocalAppTheme.current.buttonFillColor()
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        contentPadding = contentPadding,
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = fill,
            disabledContainerColor = fill,
        ),
        content = content,
    )
}

/** Переключатели и чипы поверх содержимого используют ту же тонировку кнопок. */
@Composable
private fun glassFilterChipColors() = FilterChipDefaults.filterChipColors(
    containerColor = LocalAppTheme.current.buttonFillColor(),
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
