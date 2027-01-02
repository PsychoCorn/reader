package io.github.psychocorn.reader

import androidx.lifecycle.ViewModel
import io.github.psychocorn.reader.core.library.model.SourceIssue

/** Запрос открытия файла, пришедший из другого приложения через ACTION_VIEW. */
data class ExternalOpenRequest(
    val uri: String,
    val mimeType: String?,
) {
    val key: String get() = "$uri|${mimeType.orEmpty()}"
}

/**
 * Состояние навигации хоста, переживающее поворот Activity.
 */
class ReaderHostViewModel : ViewModel() {
    var pendingSourceIssue: SourceIssue? = null
    var pendingExternalOpen: ExternalOpenRequest? = null
    var lastHandledExternalKey: String? = null

    /**
     * Холодный старт/пересоздание Activity. Один и тот же ACTION_VIEW из
     * исходного Intent не должен обрабатываться повторно после поворота,
     * когда ViewModel пережил пересоздание и уже помнит ключ запроса.
     * После смерти процесса ViewModel новый, поэтому запрос поднимется снова.
     */
    fun queueExternalOnCreate(request: ExternalOpenRequest?) {
        if (request != null && lastHandledExternalKey != request.key) {
            pendingExternalOpen = request
        }
    }

    /** Новый явный ACTION_VIEW (включая повторное открытие того же URI). */
    fun queueExternalOnNewIntent(request: ExternalOpenRequest?) {
        if (request != null) pendingExternalOpen = request
    }

    /**
     * Забирает отложенный запрос ровно один раз, только когда FragmentManager
     * не в состоянии saved (иначе replace/commit невозможен). Если состояние
     * сохранено — запрос остаётся до onResume.
     */
    fun takeExternalForDelivery(stateSaved: Boolean): ExternalOpenRequest? {
        if (stateSaved) return null
        val request = pendingExternalOpen ?: return null
        pendingExternalOpen = null
        lastHandledExternalKey = request.key
        return request
    }

    fun consumePendingSourceIssue(): SourceIssue? {
        val issue = pendingSourceIssue
        pendingSourceIssue = null
        return issue
    }
}
