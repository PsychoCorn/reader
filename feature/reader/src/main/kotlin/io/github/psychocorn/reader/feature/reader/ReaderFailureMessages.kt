package io.github.psychocorn.reader.feature.reader

import io.github.psychocorn.reader.rendering.api.session.RenderFailure

/** Понятное пользователю сообщение по типизированной причине отказа. */
fun failureMessage(reason: RenderFailure): String = when (reason) {
    RenderFailure.UnsupportedFormat ->
        "Этот формат документа пока не поддерживается."

    RenderFailure.CorruptedOrUnreadable ->
        "Не удалось прочитать документ: он повреждён или недоступен."

    RenderFailure.PasswordRequired ->
        "Документ защищён паролем."

    RenderFailure.TooLarge ->
        "Документ слишком большой для открытия на этом устройстве."

    RenderFailure.EngineUnavailable ->
        "Для этого документа нет доступного движка."

    RenderFailure.Internal ->
        "Внутренняя ошибка при открытии документа."
}
