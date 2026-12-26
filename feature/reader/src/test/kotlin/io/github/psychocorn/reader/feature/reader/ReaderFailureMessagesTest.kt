package io.github.psychocorn.reader.feature.reader

import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderFailureMessagesTest {
    private val allFailures = listOf(
        RenderFailure.UnsupportedFormat,
        RenderFailure.CorruptedOrUnreadable,
        RenderFailure.PasswordRequired,
        RenderFailure.TooLarge,
        RenderFailure.EngineUnavailable,
        RenderFailure.Internal,
    )

    @Test
    fun everyTypedFailureHasANonBlankMessage() {
        val messages = allFailures.map(::failureMessage)

        messages.forEach { message ->
            assertTrue("Сообщение должно быть содержательным", message.isNotBlank())
        }
        assertEquals(allFailures.size, messages.toSet().size)
    }

    @Test
    fun messagesExplainTheCategoryWithoutEngineDetails() {
        assertTrue(failureMessage(RenderFailure.PasswordRequired).contains("парол", ignoreCase = true))
        assertTrue(failureMessage(RenderFailure.EngineUnavailable).contains("движ", ignoreCase = true))
        assertTrue(failureMessage(RenderFailure.TooLarge).contains("больш", ignoreCase = true))
    }
}
