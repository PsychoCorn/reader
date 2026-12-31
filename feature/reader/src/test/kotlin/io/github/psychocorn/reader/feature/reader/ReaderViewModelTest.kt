package io.github.psychocorn.reader.feature.reader

import android.net.Uri
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReaderTheme
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import io.github.psychocorn.reader.rendering.api.registry.RendererRegistry
import io.github.psychocorn.reader.rendering.api.session.RenderEvent
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import io.github.psychocorn.reader.testing.rendering.FakeBoundSurface
import io.github.psychocorn.reader.testing.rendering.FakeDocumentSpec
import io.github.psychocorn.reader.testing.rendering.FakeRenderingEngine
import io.github.psychocorn.reader.testing.rendering.FakeSurfaceBinder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderViewModelTest {
    private val engineId = EngineId("vm-fake-engine")
    private val documentId = DocumentId("vm-doc")
    private val descriptor = DocumentDescriptor(
        id = documentId,
        displayName = "vm-document.fake",
        format = DocumentFormat.TXT,
        sizeBytes = 64,
    )

    @Test
    fun initialStateIsIdle() = viewModelTest {
        val harness = harness()

        assertEquals(ReaderUiState.Idle, harness.viewModel.uiState.value)
        assertNull("До открытия поверхность не привязывается", harness.viewModel.bindSurface(TestHost))
    }

    @Test
    fun openMapsReadyCapabilitiesProgressEventsAndClose() = viewModelTest {
        val harness = harness(appFlowSpec())
        val viewModel = harness.viewModel

        viewModel.open(harness.source)
        assertEquals(ReaderUiState.Loading(descriptor.displayName), viewModel.uiState.value)
        advanceUntilIdle()

        val ready = viewModel.requireReady()
        assertEquals("Фейковая текучая книга", ready.title)
        assertEquals(descriptor, ready.document.descriptor)
        assertEquals(listOf("Фейковый автор"), ready.document.authors)
        assertEquals(descriptor.id, ready.locator?.documentId)
        assertEquals(PositionAnchor.Flow("fake-flow-1", "section-0", "position-0"), ready.locator?.anchor)
        assertEquals(ReadingProgress.Fraction(0.0), ready.progress)
        assertEquals(RenderPreferences(), ready.preferences)
        assertTrue(ready.actions.showToc)
        assertTrue(ready.actions.showStepNavigation)
        assertTrue(ready.actions.canGoForward)
        assertFalse(ready.actions.canGoBackward)
        assertTrue(ready.actions.showTheme)
        assertTrue(ready.actions.showTextSize)
        assertFalse(ready.actions.showPageJump)
        assertNull(ready.selectedText)
        assertNull(ready.pendingExternalLink)

        val session = harness.engine.openedSessions.single()
        val bound = viewModel.bindSurface(TestHost) as FakeBoundSurface
        assertEquals(PositionAnchor.Flow("fake-flow-1", "section-0", "position-0"), bound.locatorAtBind?.anchor)
        assertSame(TestHost, bound.host)

        viewModel.goForward()
        advanceUntilIdle()
        val forward = viewModel.requireReady()
        assertEquals(PositionAnchor.Flow("fake-flow-1", "section-1", "position-1"), forward.locator?.anchor)
        assertEquals(ReadingProgress.Fraction(0.25), forward.progress)
        assertTrue(forward.actions.canGoBackward)
        assertTrue(forward.actions.canGoForward)

        viewModel.goBackward()
        advanceUntilIdle()
        assertEquals(PositionAnchor.Flow("fake-flow-1", "section-0", "position-0"), viewModel.requireReady().locator?.anchor)

        session.emitEvent(RenderEvent.SelectionChanged("выбранный фрагмент"))
        advanceUntilIdle()
        assertEquals("выбранный фрагмент", viewModel.requireReady().selectedText)
        viewModel.clearSelection()
        assertNull(viewModel.requireReady().selectedText)

        session.emitEvent(RenderEvent.ExternalLink("https://example.invalid/read"))
        advanceUntilIdle()
        assertEquals("https://example.invalid/read", viewModel.requireReady().pendingExternalLink)
        viewModel.dismissExternalLink()
        assertNull(viewModel.requireReady().pendingExternalLink)

        session.fail(RenderFailure.TooLarge)
        advanceUntilIdle()
        assertEquals(ReaderUiState.Failed(RenderFailure.TooLarge), viewModel.uiState.value)
        assertNull("После FAILED новая поверхность не привязывается", viewModel.bindSurface(TestHost))

        viewModel.close()
        assertEquals(ReaderUiState.Idle, viewModel.uiState.value)
        assertTrue("close закрывает сеанс", session.isClosed)
        assertTrue("close сеанса закрывает связанную поверхность", bound.isClosed)
        assertNull(viewModel.bindSurface(TestHost))
        viewModel.close()
        assertEquals(ReaderUiState.Idle, viewModel.uiState.value)
    }

    @Test
    fun pagedCapabilitiesExposeOnlyAvailableActionsAndPageJump() = viewModelTest {
        val harness = harness(FakeDocumentSpec.paged(pages = 4, title = "Фейковый PDF-подобный документ"))
        val viewModel = harness.viewModel
        viewModel.open(harness.source)
        advanceUntilIdle()

        val ready = viewModel.requireReady()
        assertEquals(ReadingProgress.Pages(1, 4), ready.progress)
        assertTrue(ready.actions.showPageJump)
        assertTrue(ready.actions.showStepNavigation)
        assertFalse(ready.actions.showToc)
        assertFalse(ready.actions.showTheme)
        assertFalse(ready.actions.showTextSize)
        assertFalse(ready.actions.showSettings)
        assertTrue(ready.actions.canGoForward)
        assertFalse(ready.actions.canGoBackward)

        assertNull("Номер страницы с нулём отвергается до сеанса", viewModel.jumpToPage(0))
        assertNull("Номер больше total отвергается", viewModel.jumpToPage(5))
        assertEquals(ReadingProgress.Pages(1, 4), viewModel.requireReady().progress)

        viewModel.jumpToPage(3)
        advanceUntilIdle()
        val jumped = viewModel.requireReady()
        assertEquals(ReadingProgress.Pages(3, 4), jumped.progress)
        assertEquals(PositionAnchor.Page(pageIndex = 2), jumped.locator?.anchor)

        viewModel.goBackward()
        advanceUntilIdle()
        assertEquals(ReadingProgress.Pages(2, 4), viewModel.requireReady().progress)

        assertNull("Неподдержанное оформление не отправляется движку", viewModel.setTheme(ReaderTheme.DARK))
        assertNull("Неподдержанный размер текста не отправляется движку", viewModel.setTextScale(1.2f))
        assertEquals(RenderPreferences(), viewModel.requireReady().preferences)
    }

    @Test
    fun supportedPreferenceCommandsAccumulateAndEngineFiltersRequestedPreferences() = viewModelTest {
        val harness = harness(appFlowSpec())
        val viewModel = harness.viewModel
        viewModel.open(harness.source)
        advanceUntilIdle()

        viewModel.setTextScale(1.2f)
        advanceUntilIdle()
        assertEquals(1.2f, viewModel.requireReady().preferences.textScale)

        viewModel.setTheme(ReaderTheme.DARK)
        advanceUntilIdle()
        val afterTheme = viewModel.requireReady()
        assertEquals(1.2f, afterTheme.preferences.textScale)
        assertEquals(ReaderTheme.DARK, afterTheme.preferences.theme)

        viewModel.updatePreferences(
            RenderPreferences(
                textScale = 1.4f,
                theme = ReaderTheme.SEPIA,
                fontFamily = "unsupported-font",
                lineHeight = 2.2f,
                margins = 42f,
            ),
        )
        advanceUntilIdle()
        val filtered = viewModel.requireReady()
        assertEquals(
            RenderPreferences(textScale = 1.4f, theme = ReaderTheme.SEPIA),
            filtered.preferences,
        )
        assertEquals(PositionAnchor.Flow("fake-flow-1", "section-0", "position-0"), filtered.locator?.anchor)
    }

    @Test
    fun typedFailuresAndMissingEngineBecomeFailedUiState() = viewModelTest {
        val password = harness(appFlowSpec(), openFailure = RenderFailure.PasswordRequired)
        password.viewModel.open(password.source)
        advanceUntilIdle()
        assertEquals(
            ReaderUiState.Failed(RenderFailure.PasswordRequired),
            password.viewModel.uiState.value,
        )
        assertTrue(password.engine.openedSessions.isEmpty())

        val noEngine = harness(appFlowSpec(), includeEngine = false)
        noEngine.viewModel.open(noEngine.source)
        advanceUntilIdle()
        assertEquals(
            ReaderUiState.Failed(RenderFailure.EngineUnavailable),
            noEngine.viewModel.uiState.value,
        )
        assertNull(noEngine.viewModel.bindSurface(TestHost))

        val unsupported = harness(
            appFlowSpec(),
            supportedFormats = setOf(DocumentFormat.PDF),
        )
        unsupported.viewModel.open(unsupported.source)
        advanceUntilIdle()
        assertEquals(
            ReaderUiState.Failed(RenderFailure.EngineUnavailable),
            unsupported.viewModel.uiState.value,
        )
        assertTrue(unsupported.engine.openedSessions.isEmpty())

        val throwing = harness(appFlowSpec(), openException = IllegalStateException("сбой движка"))
        throwing.viewModel.open(throwing.source)
        advanceUntilIdle()
        assertEquals(
            ReaderUiState.Failed(RenderFailure.Internal),
            throwing.viewModel.uiState.value,
        )
    }

    @Test
    fun missingBinderLeavesSessionReadyAndBindReturnsNull() = viewModelTest {
        val harness = harness(appFlowSpec(), includeBinder = false)
        harness.viewModel.open(harness.source)
        advanceUntilIdle()

        assertNotNull(harness.viewModel.requireReady())
        assertNull(harness.viewModel.bindSurface(TestHost))
        assertFalse(harness.engine.openedSessions.single().isClosed)
    }

    @Test
    fun openingAnotherDocumentClosesPreviousSessionAndItsSurfaceBeforeLoading() = viewModelTest {
        val harness = harness(appFlowSpec())
        val viewModel = harness.viewModel
        viewModel.open(harness.source)
        advanceUntilIdle()
        val firstSession = harness.engine.openedSessions.single()
        val firstSurface = viewModel.bindSurface(TestHost) as FakeBoundSurface

        viewModel.open(harness.source)
        assertTrue("Старый сеанс закрывается до открытия следующего", firstSession.isClosed)
        assertTrue("Старая поверхность закрывается вместе с сеансом", firstSurface.isClosed)
        assertEquals(ReaderUiState.Loading(descriptor.displayName), viewModel.uiState.value)

        advanceUntilIdle()
        assertEquals(2, harness.engine.openedSessions.size)
        val secondSession = harness.engine.openedSessions.last()
        assertFalse(secondSession.isClosed)
        assertEquals(PositionAnchor.Flow("fake-flow-1", "section-0", "position-0"), viewModel.requireReady().locator?.anchor)
        val secondSurface = viewModel.bindSurface(TestHost) as FakeBoundSurface
        assertFalse(secondSurface.isClosed)
        val rebindOld = runCatching {
            FakeSurfaceBinder(engineId).bind(TestHost, firstSession)
        }.exceptionOrNull()
        assertTrue("К закрытому старому сеансу нельзя привязать поверхность", rebindOld is IllegalStateException)
        viewModel.close()
        assertTrue(secondSession.isClosed)
        assertTrue(secondSurface.isClosed)
    }

    @Test
    fun closingDuringPendingOpenCancelsItWithoutPublishingLateSession() = viewModelTest {
        val gate = CompletableDeferred<Unit>()
        val harness = harness(appFlowSpec(), openGate = gate)
        val viewModel = harness.viewModel

        viewModel.open(harness.source)
        runCurrent()
        assertEquals(ReaderUiState.Loading(descriptor.displayName), viewModel.uiState.value)
        assertTrue(harness.engine.openedSessions.isEmpty())

        viewModel.close()
        assertEquals(ReaderUiState.Idle, viewModel.uiState.value)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(ReaderUiState.Idle, viewModel.uiState.value)
        assertTrue("Отменённое открытие не должно оставить сеанс", harness.engine.openedSessions.isEmpty())
    }

    @Test
    fun secondOpenSupersedesFirstPendingOpen() = viewModelTest {
        val gate = CompletableDeferred<Unit>()
        val harness = harness(appFlowSpec(), openGate = gate)
        val viewModel = harness.viewModel

        val firstJob = viewModel.open(harness.source)
        runCurrent()
        val secondJob = viewModel.open(harness.source)
        assertTrue(firstJob.isCancelled || firstJob.isCompleted)
        assertFalse(secondJob.isCompleted)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, harness.engine.openedSessions.size)
        assertEquals(ReaderUiState.Ready::class, viewModel.uiState.value::class)
        assertFalse(harness.engine.openedSessions.single().isClosed)
        viewModel.close()
    }

    @Test
    fun surfaceCanBeClosedAndReboundWithoutClosingSessionOrLosingPosition() = viewModelTest {
        val harness = harness(appFlowSpec())
        val viewModel = harness.viewModel
        viewModel.open(harness.source)
        advanceUntilIdle()
        val session = harness.engine.openedSessions.single()
        val firstSurface = viewModel.bindSurface(TestHost) as FakeBoundSurface

        viewModel.goForward()
        advanceUntilIdle()
        val movedAnchor = PositionAnchor.Flow("fake-flow-1", "section-1", "position-1")
        assertEquals(movedAnchor, viewModel.requireReady().locator?.anchor)

        firstSurface.close()
        assertTrue(firstSurface.isClosed)
        assertFalse("Закрытие поверхности не закрывает сеанс", session.isClosed)
        assertEquals(movedAnchor, viewModel.requireReady().locator?.anchor)

        val rebound = viewModel.bindSurface(TestHost) as FakeBoundSurface
        assertEquals("Новая поверхность применяет последнюю цель", movedAnchor, rebound.locatorAtBind?.anchor)
        assertEquals(1, harness.engine.openedSessions.size)
        assertFalse(rebound.isClosed)
        rebound.close()
        assertEquals(movedAnchor, viewModel.requireReady().locator?.anchor)
        viewModel.close()
    }

    @Test
    fun rejectedGoToLeavesUiStateUnchanged() = viewModelTest {
        val harness = harness(appFlowSpec())
        val viewModel = harness.viewModel
        viewModel.open(harness.source)
        advanceUntilIdle()
        val before = viewModel.requireReady()

        viewModel.goTo(Locator(DocumentId("foreign"), PositionAnchor.Flow("fake-flow-1", null, "position-3")))
        advanceUntilIdle()
        assertEquals(before, viewModel.requireReady())
    }

    @Test
    fun viewModelStoreClearInvokesOnClearedAndReleasesBoundResources() = viewModelTest {
        val spec = appFlowSpec()
        val engine = fakeEngine(spec)
        val binder = FakeSurfaceBinder(engineId)
        val registry = RendererRegistry(listOf(engine), listOf(binder))
        val store = ViewModelStore()
        val viewModel = ViewModelProvider(store, ReaderViewModel.Factory(registry))[ReaderViewModel::class.java]
        val source = TestSource(descriptor)

        viewModel.open(source)
        advanceUntilIdle()
        val session = engine.openedSessions.single()
        val bound = viewModel.bindSurface(TestHost) as FakeBoundSurface

        store.clear()

        assertEquals(ReaderUiState.Idle, viewModel.uiState.value)
        assertTrue("onCleared должен закрыть сеанс", session.isClosed)
        assertTrue("onCleared должен освободить связанную поверхность", bound.isClosed)
    }

    @Test
    fun menuAutoHidesAfterDefaultThreeSecondsAndInteractionResetsTimer() = viewModelTest {
        val viewModel = harness().viewModel

        assertTrue(viewModel.menuExpanded.value)
        assertEquals(ReaderMenuSettings.DEFAULT_AUTO_HIDE_MILLIS, viewModel.menuAutoHideMillis.value)

        advanceTimeBy(2_999)
        runCurrent()
        assertTrue("До трёх секунд бездействия меню ещё раскрыто", viewModel.menuExpanded.value)

        viewModel.notifyMenuInteraction()
        advanceTimeBy(2_999)
        runCurrent()
        assertTrue("Взаимодействие должно заново запустить отсчёт", viewModel.menuExpanded.value)

        advanceTimeBy(1)
        runCurrent()
        assertFalse("После трёх секунд бездействия меню должно свернуться", viewModel.menuExpanded.value)
    }

    @Test
    fun menuAutoHideDelayIsConfigurableAndZeroDisablesTimer() = viewModelTest {
        val viewModel = harness().viewModel

        assertFalse(viewModel.setMenuAutoHideMillis(-1))
        assertFalse(viewModel.setMenuAutoHideMillis(ReaderMenuSettings.MAX_AUTO_HIDE_MILLIS + 1))
        assertTrue(viewModel.setMenuAutoHideMillis(5_000L))
        assertEquals(5_000L, viewModel.menuAutoHideMillis.value)

        advanceTimeBy(4_999)
        runCurrent()
        assertTrue(viewModel.menuExpanded.value)
        advanceTimeBy(1)
        runCurrent()
        assertFalse("Новая задержка должна применяться к активному таймеру", viewModel.menuExpanded.value)

        viewModel.toggleMenu()
        assertTrue(viewModel.menuExpanded.value)
        assertTrue(viewModel.setMenuAutoHideMillis(ReaderMenuSettings.NEVER_MILLIS))
        advanceTimeBy(120_000)
        runCurrent()
        assertTrue("Значение 0 отключает автоскрытие", viewModel.menuExpanded.value)
    }

    @Test
    fun menuTimerIsHeldWhileModalDialogIsOpenAndRestartsAfterRelease() = viewModelTest {
        val viewModel = harness().viewModel

        advanceTimeBy(2_500)
        runCurrent()
        viewModel.setMenuTimerHeld(true)
        advanceTimeBy(30_000)
        runCurrent()
        assertTrue("Пока открыт диалог, меню не должно сворачиваться по таймеру", viewModel.menuExpanded.value)

        viewModel.setMenuTimerHeld(false)
        advanceTimeBy(2_999)
        runCurrent()
        assertTrue(viewModel.menuExpanded.value)
        advanceTimeBy(1)
        runCurrent()
        assertFalse(viewModel.menuExpanded.value)
    }

    @Test
    fun overlappingMenuHoldRequestsKeepTimerPausedUntilLastRelease() = viewModelTest {
        val viewModel = harness().viewModel

        viewModel.setMenuTimerHeld(true)
        viewModel.setMenuTimerHeld(true)
        advanceTimeBy(10_000)
        runCurrent()
        assertTrue(viewModel.menuExpanded.value)

        viewModel.setMenuTimerHeld(false)
        advanceTimeBy(10_000)
        runCurrent()
        assertTrue("Второе удержание всё ещё должно блокировать таймер", viewModel.menuExpanded.value)

        viewModel.setMenuTimerHeld(false)
        advanceTimeBy(2_999)
        runCurrent()
        assertTrue(viewModel.menuExpanded.value)
        advanceTimeBy(1)
        runCurrent()
        assertFalse("После последнего освобождения таймер должен запуститься заново", viewModel.menuExpanded.value)
    }

    @Test
    fun menuCollapsesImmediatelyOutsideAndTogglesByCornerButton() = viewModelTest {
        val viewModel = harness().viewModel

        viewModel.collapseMenu()
        assertFalse(viewModel.menuExpanded.value)
        advanceTimeBy(10_000)
        runCurrent()
        assertFalse("Свёрнутое меню не раскрывается таймером", viewModel.menuExpanded.value)

        viewModel.toggleMenu()
        assertTrue(viewModel.menuExpanded.value)
        advanceTimeBy(1_000)
        runCurrent()
        viewModel.toggleMenu()
        assertFalse("Кнопка в углу сворачивает раскрытое меню сразу", viewModel.menuExpanded.value)

        viewModel.toggleMenu()
        assertTrue(viewModel.menuExpanded.value)
        advanceTimeBy(2_999)
        runCurrent()
        assertTrue(viewModel.menuExpanded.value)
        advanceTimeBy(1)
        runCurrent()
        assertFalse("Повторное раскрытие снова запускает таймер", viewModel.menuExpanded.value)
    }

    private fun viewModelTest(block: suspend TestScope.() -> Unit) {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            runTest(dispatcher) {
                block()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun harness(
        spec: FakeDocumentSpec = appFlowSpec(),
        supportedFormats: Set<DocumentFormat> = setOf(descriptor.format),
        includeEngine: Boolean = true,
        includeBinder: Boolean = true,
        openFailure: RenderFailure? = null,
        openException: Throwable? = null,
        openGate: CompletableDeferred<Unit>? = null,
    ): Harness {
        val engine = fakeEngine(spec, supportedFormats, openFailure, openException, openGate)
        val binder = if (includeBinder) FakeSurfaceBinder(engineId) else null
        val engines = if (includeEngine) listOf(engine) else emptyList()
        val binders = listOfNotNull(binder)
        val registry = RendererRegistry(engines, binders)
        return Harness(
            engine = engine,
            registry = registry,
            viewModel = ReaderViewModel(registry),
            source = TestSource(descriptor),
        )
    }

    private fun fakeEngine(
        spec: FakeDocumentSpec,
        supportedFormats: Set<DocumentFormat> = setOf(descriptor.format),
        openFailure: RenderFailure? = null,
        openException: Throwable? = null,
        openGate: CompletableDeferred<Unit>? = null,
    ) = FakeRenderingEngine(
        id = engineId,
        supportedFormats = supportedFormats,
        documents = mapOf(documentId to spec),
        openFailure = openFailure,
        openException = openException,
        openGate = openGate,
    )

    private fun appFlowSpec() = FakeDocumentSpec.flow(
        steps = 5,
        capabilities = FakeDocumentSpec.flowCapabilities(
            appearance = setOf(AppearanceOption.THEME),
            zoom = setOf(ZoomMode.TEXT_SIZE),
        ),
    )

    private fun ReaderViewModel.requireReady(): ReaderUiState.Ready =
        uiState.value as? ReaderUiState.Ready
            ?: throw AssertionError("Ожидалось Ready, получено ${uiState.value}")

    private data class Harness(
        val engine: FakeRenderingEngine,
        val registry: RendererRegistry,
        val viewModel: ReaderViewModel,
        val source: DocumentSource,
    )
}

private class TestSource(
    override val descriptor: DocumentDescriptor,
) : DocumentSource {
    override val file: File = File("unused-${descriptor.id.value}.fake")
    override val uri: Uri
        get() = error("Фейковый движок не читает Uri")
}

private object TestHost : ReaderSurfaceHost {
    override val activity: FragmentActivity
        get() = error("Фейковый binder без placeholder не читает activity")
    override val fragmentManager: FragmentManager
        get() = error("Фейковый binder без placeholder не читает fragmentManager")
    override val container: FrameLayout
        get() = error("Фейковый binder без placeholder не читает container")
    override val viewLifecycleOwner: LifecycleOwner
        get() = error("Фейковый binder без placeholder не читает viewLifecycleOwner")
}
