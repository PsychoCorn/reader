package io.github.psychocorn.reader.testing.rendering

import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.model.TocEntry
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import io.github.psychocorn.reader.rendering.api.session.GoToResult
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.session.RenderState
import io.github.psychocorn.reader.rendering.api.surface.BoundSurface
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue

/**
 * Один переиспользуемый набор контрактных проверок для фейка и будущих
 * реальных адаптеров.
 *
 * Набор не знает формата и не импортирует реализации движков. Проверяются
 * открытие и согласованность возможностей, выданный движком [Locator],
 * отказы при чужих и неизвестных якорях, границы шагов, фильтрация
 * [RenderPreferences] без потери позиции, bind/rebind и закрытие.
 *
 * Для документа, к которому применяется набор, должно быть возможно пройти
 * вперёд до конца; это позволяет проверить обе границы. Вызывающий код
 * оборачивает [runAll] в `runTest` или `runBlocking`.
 */
class RenderingContractChecks(
    private val fixture: RenderingContractFixture,
    private val timeoutMillis: Long = 10_000,
) {
    suspend fun runAll() {
        openReturnsConsistentReadyDocument()
        issuedLocatorIsAcceptedAndInvalidAnchorsAreRejected()
        stepNavigationHonoursBoundaries()
        updateAppliesOnlySupportedPreferencesAndKeepsPosition()
        bindRebindAndCloseLifecycle()
    }

    suspend fun openReturnsConsistentReadyDocument() {
        val source = fixture.createSource()
        assertTrue(
            "Движок ${fixture.engine.id.value} не поддерживает формат тестового документа",
            fixture.engine.supports(source.descriptor.format),
        )
        val session = openReady(source)
        try {
            val state = session.state.value
            val document = session.document
            assertEquals("engineId сеанса должен совпадать с движком", fixture.engine.id, session.engineId)
            assertEquals("Дескриптор должен происходить из DocumentSource", source.descriptor, document.descriptor)
            assertEquals(RenderState.Phase.READY, state.phase)
            assertEquals("У готового сеанса не должно быть ошибки", null, state.failure)
            assertEquals("Binder должен относиться к движку сеанса", session.engineId, fixture.binder.engineId)
            if (document.capabilities.toc) {
                assertTrue(
                    "capabilities.toc == true требует непустого оглавления",
                    document.toc.isNotEmpty(),
                )
            }
            assertValidToc(document.toc, source.descriptor.id)

            val bound = fixture.binder.bind(fixture.createHost(), session)
            try {
                val positioned = awaitState(session, "подтверждённая позиция и прогресс после bind") {
                    it.phase == RenderState.Phase.READY && it.locator != null && it.progress != null
                }
                assertEquals(
                    "Locator должен относиться к открытому документу",
                    source.descriptor.id,
                    positioned.locator!!.documentId,
                )
                assertTrue(
                    "Готовый сеанс после bind должен сообщать прогресс",
                    positioned.progress != null,
                )
                if (document.capabilities.pageJump) {
                    assertTrue(
                        "pageJump допустим только при стабильном страничном прогрессе",
                        positioned.progress is ReadingProgress.Pages,
                    )
                }
            } finally {
                bound.close()
            }
        } finally {
            session.close()
        }
    }

    suspend fun issuedLocatorIsAcceptedAndInvalidAnchorsAreRejected() {
        val session = openReadyAndBound()
        val bound = session.surface
        try {
            val issued = awaitIssuedLocator(session.session)
            assertEquals(
                "Повторный goTo к выданному якорю должен быть принят",
                GoToResult.Accepted,
                session.session.goTo(issued.copy(progression = 0.123)),
            )
            awaitAnchor(session.session, issued.anchor)

            val foreignId = DocumentId(issued.documentId.value + "-contract-foreign")
            assertEquals(
                "Якорь чужого документа должен отвергаться как WrongDocument",
                GoToResult.WrongDocument,
                session.session.goTo(issued.copy(documentId = foreignId)),
            )
            assertEquals(
                "После WrongDocument позиция не меняется",
                issued.anchor,
                session.session.state.value.locator?.anchor,
            )

            val unknown = Locator(
                documentId = issued.documentId,
                anchor = PositionAnchor.Flow(
                    scheme = "contract-unsupported-anchor",
                    sectionId = "unknown",
                    value = "unknown",
                ),
            )
            assertEquals(
                "Неизвестная схема якоря должна отвергаться как UnsupportedAnchor",
                GoToResult.UnsupportedAnchor,
                session.session.goTo(unknown),
            )
            assertEquals(
                "После UnsupportedAnchor позиция не меняется",
                issued.anchor,
                session.session.state.value.locator?.anchor,
            )

            fixture.outOfRangeLocator(issued)?.let { outOfRange ->
                assertEquals(
                    "Якорь вне диапазона должен отвергаться как OutOfRange",
                    GoToResult.OutOfRange,
                    session.session.goTo(outOfRange),
                )
                assertEquals(
                    "После OutOfRange позиция не меняется",
                    issued.anchor,
                    session.session.state.value.locator?.anchor,
                )
            }
            assertEquals(RenderState.Phase.READY, session.session.state.value.phase)
        } finally {
            bound.close()
            session.session.close()
        }
    }

    suspend fun stepNavigationHonoursBoundaries() {
        val opened = openReadyAndBound()
        val session = opened.session
        try {
            awaitIssuedLocator(session)
            val capabilities = session.document.capabilities
            if (!capabilities.stepNavigation) {
                assertFalse("Без stepNavigation canGoBackward должен быть false", session.state.value.canGoBackward)
                assertFalse("Без stepNavigation canGoForward должен быть false", session.state.value.canGoForward)
                val anchorBefore = session.state.value.locator?.anchor
                assertFalse("Без stepNavigation goBackward возвращает false", session.goBackward())
                assertFalse("Без stepNavigation goForward возвращает false", session.goForward())
                assertEquals(anchorBefore, session.state.value.locator?.anchor)
                return
            }

            assertFalse("Открытие без initial должно начинаться с границы назад", session.state.value.canGoBackward)
            val startAnchor = session.state.value.locator?.anchor
            assertFalse("goBackward на первой позиции должен вернуть false", session.goBackward())
            assertEquals(startAnchor, session.state.value.locator?.anchor)

            var forwardMoves = 0
            while (session.state.value.canGoForward) {
                assertTrue("Слишком много шагов вперёд — возможно, нарушен инвариант границы", forwardMoves < MAX_STEPS)
                val previousAnchor = session.state.value.locator?.anchor
                assertTrue("goForward при canGoForward == true должен вернуть true", session.goForward())
                awaitAnchorChanged(session, previousAnchor)
                forwardMoves += 1
            }
            assertTrue(
                "Ожидалось не меньше ${fixture.expectedForwardSteps} шагов вперёд, получено $forwardMoves",
                forwardMoves >= fixture.expectedForwardSteps,
            )
            assertFalse("В конце документа canGoForward должен быть false", session.state.value.canGoForward)
            val endAnchor = session.state.value.locator?.anchor
            assertFalse("goForward в конце документа возвращает false", session.goForward())
            assertEquals("Неуспешный goForward не меняет позицию", endAnchor, session.state.value.locator?.anchor)

            var backwardMoves = 0
            while (session.state.value.canGoBackward) {
                assertTrue("Слишком много шагов назад — возможно, нарушен инвариант границы", backwardMoves < MAX_STEPS)
                val previousAnchor = session.state.value.locator?.anchor
                assertTrue("goBackward при canGoBackward == true должен вернуть true", session.goBackward())
                awaitAnchorChanged(session, previousAnchor)
                backwardMoves += 1
            }
            assertEquals("Шаги назад должны вернуть к началу", forwardMoves, backwardMoves)
            assertFalse("В начале документа canGoBackward должен быть false", session.state.value.canGoBackward)
            val returnedAnchor = session.state.value.locator?.anchor
            assertFalse("goBackward в начале документа возвращает false", session.goBackward())
            assertEquals("Неуспешный goBackward не меняет позицию", returnedAnchor, session.state.value.locator?.anchor)
            assertEquals(startAnchor, returnedAnchor)
        } finally {
            opened.surface.close()
            session.close()
        }
    }

    suspend fun updateAppliesOnlySupportedPreferencesAndKeepsPosition() {
        val opened = openReadyAndBound()
        val session = opened.session
        try {
            awaitIssuedLocator(session)
            val capabilities = session.document.capabilities
            if (capabilities.stepNavigation && fixture.expectedForwardSteps > 0) {
                val previousAnchor = session.state.value.locator?.anchor
                assertTrue("Перед update нужен переход со стартовой позиции", session.goForward())
                awaitAnchorChanged(session, previousAnchor)
            }

            val before = session.state.value
            val anchorBefore = before.locator?.anchor
                ?: throw AssertionError("У готового сеанса должен быть Locator")
            val requested = RenderPreferences(
                textScale = if (ZoomMode.TEXT_SIZE in capabilities.zoom) 1.25f else 0.75f,
                theme = if (AppearanceOption.THEME in capabilities.appearance) {
                    if (before.preferences.theme == io.github.psychocorn.reader.rendering.api.model.ReaderTheme.DARK) {
                        io.github.psychocorn.reader.rendering.api.model.ReaderTheme.LIGHT
                    } else {
                        io.github.psychocorn.reader.rendering.api.model.ReaderTheme.DARK
                    }
                } else {
                    io.github.psychocorn.reader.rendering.api.model.ReaderTheme.SEPIA
                },
                fontFamily = if (AppearanceOption.FONT_FAMILY in capabilities.appearance) {
                    "contract-serif"
                } else {
                    "contract-unsupported-font"
                },
                lineHeight = if (AppearanceOption.LINE_HEIGHT in capabilities.appearance) 1.6f else 2.4f,
                margins = if (AppearanceOption.MARGINS in capabilities.appearance) 18f else 48f,
            )
            val expected = RenderPreferences(
                textScale = if (ZoomMode.TEXT_SIZE in capabilities.zoom) {
                    requested.textScale
                } else {
                    before.preferences.textScale
                },
                theme = if (AppearanceOption.THEME in capabilities.appearance) {
                    requested.theme
                } else {
                    before.preferences.theme
                },
                fontFamily = if (AppearanceOption.FONT_FAMILY in capabilities.appearance) {
                    requested.fontFamily
                } else {
                    before.preferences.fontFamily
                },
                lineHeight = if (AppearanceOption.LINE_HEIGHT in capabilities.appearance) {
                    requested.lineHeight
                } else {
                    before.preferences.lineHeight
                },
                margins = if (AppearanceOption.MARGINS in capabilities.appearance) {
                    requested.margins
                } else {
                    before.preferences.margins
                },
            )

            session.update(requested)
            val after = awaitState(session, "эффективные RenderPreferences после update") {
                it.phase == RenderState.Phase.READY && it.preferences == expected
            }
            assertEquals(
                "update обязан применить только поддержанное подмножество настроек",
                expected,
                after.preferences,
            )
            assertEquals(
                "Смена настроек не должна менять смысловой якорь позиции",
                anchorBefore,
                after.locator?.anchor,
            )
        } finally {
            opened.surface.close()
            session.close()
        }
    }

    suspend fun bindRebindAndCloseLifecycle() {
        val probe = openReadyAndBound()
        val issued: Locator
        try {
            issued = awaitIssuedLocator(probe.session)
        } finally {
            probe.surface.close()
            probe.session.close()
        }

        val source = fixture.createSource()
        val session = openReady(source)
        val firstHost = fixture.createHost()
        var bound: BoundSurface? = null
        try {
            val capabilities = session.document.capabilities
            val beforeMove = session.state.value.locator?.anchor
            if (capabilities.stepNavigation && fixture.expectedForwardSteps > 0) {
                assertTrue("goForward до bind должен приниматься", session.goForward())
            } else {
                assertEquals(
                    "goTo до bind должен приниматься",
                    GoToResult.Accepted,
                    session.goTo(issued),
                )
            }
            assertEquals("Команда до bind не должна закрывать сеанс", RenderState.Phase.READY, session.state.value.phase)

            bound = fixture.binder.bind(firstHost, session)
            val afterBind = awaitState(session, "сеанс READY с целью, принятой до bind") { state ->
                val anchor = state.locator?.anchor
                state.phase == RenderState.Phase.READY &&
                    anchor != null &&
                    state.progress != null &&
                    if (capabilities.stepNavigation && fixture.expectedForwardSteps > 0) {
                        anchor != beforeMove
                    } else {
                        anchor == issued.anchor
                    }
            }
            val expectedAnchor = afterBind.locator!!.anchor

            val firstSurface = bound
            assertThrows(IllegalStateException::class.java) {
                fixture.binder.bind(fixture.createHost(), session)
            }

            firstSurface.close()
            assertEquals(
                "Закрытие поверхности не закрывает сеанс",
                RenderState.Phase.READY,
                session.state.value.phase,
            )
            firstSurface.close()
            assertEquals("Повторное закрытие поверхности безопасно", RenderState.Phase.READY, session.state.value.phase)

            assertEquals(
                "После отвязки поверхности команды сеанса продолжают работать",
                GoToResult.Accepted,
                session.goTo(issued),
            )
            bound = null

            val reboundHost = fixture.createHost()
            val rebound = fixture.binder.bind(reboundHost, session)
            try {
                awaitState(session, "повторная привязка применяет последнюю цель, принятую без поверхности") {
                    it.phase == RenderState.Phase.READY &&
                        it.locator?.anchor == issued.anchor &&
                        it.progress != null
                }
            } finally {
                rebound.close()
            }
            assertNotSame("Повторная привязка создаёт новую поверхность", firstSurface, rebound)

            session.close()
            assertEquals(RenderState.Phase.CLOSED, session.state.value.phase)
            assertFalse("После close canGoForward должен быть false", session.state.value.canGoForward)
            assertFalse("После close canGoBackward должен быть false", session.state.value.canGoBackward)
            session.close()
            assertEquals("Повторное закрытие сеанса безопасно", RenderState.Phase.CLOSED, session.state.value.phase)

            assertThrows(IllegalStateException::class.java) {
                fixture.binder.bind(fixture.createHost(), session)
            }
            expectIllegalState("goTo после close") { session.goTo(issued) }
            expectIllegalState("goForward после close") { session.goForward() }
            expectIllegalState("goBackward после close") { session.goBackward() }
            expectIllegalState("update после close") { session.update(RenderPreferences()) }
            assertEquals("Состояние после запрещённых команд остаётся CLOSED", RenderState.Phase.CLOSED, session.state.value.phase)
        } finally {
            bound?.close()
            session.close()
        }
    }

    private suspend fun openReady(source: DocumentSource): RenderSession {
        val result = withTimeout(timeoutMillis) { fixture.engine.open(source) }
        val opened = when (result) {
            is OpenResult.Opened -> result.session
            is OpenResult.Failed -> throw AssertionError(
                "Движок не открыл тестовый документ: ${result.reason}",
            )
        }
        try {
            val ready = withTimeout(timeoutMillis) {
                opened.state.first { it.phase == RenderState.Phase.READY || it.phase == RenderState.Phase.FAILED }
            }
            if (ready.phase == RenderState.Phase.FAILED) {
                throw AssertionError("После open сеанс перешёл в FAILED: ${ready.failure}")
            }
            assertEquals("open должен вернуть готовый сеанс", RenderState.Phase.READY, ready.phase)
            return opened
        } catch (error: Throwable) {
            opened.close()
            throw error
        }
    }

    private suspend fun openReadyAndBound(): OpenedWithSurface {
        val session = openReady(fixture.createSource())
        return try {
            OpenedWithSurface(session, fixture.binder.bind(fixture.createHost(), session))
        } catch (error: Throwable) {
            session.close()
            throw error
        }
    }

    private suspend fun awaitIssuedLocator(session: RenderSession): Locator {
        val state = awaitState(session, "выданный движком Locator и прогресс") {
            it.phase == RenderState.Phase.READY && it.locator != null && it.progress != null
        }
        val locator = state.locator ?: throw AssertionError("Движок не выдал Locator")
        assertEquals("Выданный Locator относится к другому документу", session.document.descriptor.id, locator.documentId)
        return locator
    }

    private suspend fun awaitAnchor(session: RenderSession, anchor: PositionAnchor) {
        awaitState(session, "подтверждение якоря $anchor") {
            it.phase == RenderState.Phase.READY && it.locator?.anchor == anchor
        }
    }

    private suspend fun awaitAnchorChanged(session: RenderSession, previousAnchor: PositionAnchor?) {
        awaitState(session, "изменение якоря после шага") {
            it.phase == RenderState.Phase.READY &&
                it.locator != null &&
                it.locator?.anchor != previousAnchor
        }
    }

    private suspend fun awaitState(
        session: RenderSession,
        description: String,
        predicate: (RenderState) -> Boolean,
    ): RenderState = try {
        withTimeout(timeoutMillis) { session.state.first(predicate) }
    } catch (error: TimeoutCancellationException) {
        throw AssertionError(
            "Не дождались состояния «$description» за $timeoutMillis мс; последнее состояние: ${session.state.value}",
            error,
        )
    }

    private suspend fun expectIllegalState(message: String, block: suspend () -> Unit) {
        val thrown = try {
            block()
            null
        } catch (error: Throwable) {
            error
        }
        assertTrue(
            "$message: ожидалось IllegalStateException, получено $thrown",
            thrown is IllegalStateException,
        )
    }

    private fun assertValidToc(entries: List<TocEntry>, documentId: DocumentId) {
        entries.forEach { entry ->
            assertTrue("id записи оглавления не должен быть пустым", entry.id.isNotBlank())
            assertTrue("Заголовок записи оглавления не должен быть пустым", entry.title.isNotBlank())
            assertEquals("Цель оглавления должна относиться к документу", documentId, entry.target.documentId)
            assertValidToc(entry.children, documentId)
        }
    }

    private data class OpenedWithSurface(
        val session: RenderSession,
        val surface: BoundSurface,
    )

    private companion object {
        const val MAX_STEPS: Int = 10_000
    }
}
