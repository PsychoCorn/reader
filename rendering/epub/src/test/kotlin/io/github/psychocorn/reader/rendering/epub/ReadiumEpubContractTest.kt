@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package io.github.psychocorn.reader.rendering.epub

import android.content.Context
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.LifecycleOwner
import androidx.test.core.app.ApplicationProvider
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReaderTheme
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.session.RenderState
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder
import io.github.psychocorn.reader.testing.rendering.RenderingContractChecks
import io.github.psychocorn.reader.testing.rendering.RenderingContractFixture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.preferences.Theme
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Locator as ReadiumLocator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

/**
 * Общий контракт на реальном Readium-сеансе и реальном парсинге EPUB.
 *
 * WebView/EpubNavigatorFragment в Robolectric не поднимается, поэтому
 * представление заменено управляемой реализацией
 * [ReadiumNavigatorAttachment] через внутренний конструктор binder. Сеанс,
 * мапперы, позиции, оглавление, настройки и жизненный цикл — настоящие.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadiumEpubContractTest {

    private lateinit var context: Context
    private lateinit var activityController: ActivityController<FragmentActivity>
    private lateinit var activity: FragmentActivity
    private lateinit var file: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        activityController = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        activity = activityController.get()
        file = TestEpub.write(File(context.cacheDir, "contract-${UUID.randomUUID()}"))
    }

    @After
    fun tearDown() {
        activityController.pause().stop().destroy()
    }

    @Test
    fun realReadiumSessionPassesCommonContractWithNavigatorSeam() = runBlocking {
        val fixture = ContractFixture()
        val opened = fixture.engine.open(fixture.createSource()) as OpenResult.Opened
        try {
            val session = opened.session as ReadiumSession
            assertTrue(
                "Тестовый EPUB должен давать не меньше трёх позиций",
                session.positionModel.steps.size >= 3,
            )
        } finally {
            opened.session.close()
        }
        RenderingContractChecks(fixture).runAll()
    }

    @Test
    fun navigatorSeamReceivesTargetsPreferencesAndKeepsAnchorOnUpdate() = runBlocking {
        val attacher = RecordingNavigatorAttacher()
        val binder = ReadiumSurfaceBinder(attacher)
        val session = openSession()
        try {
            val bound = binder.bind(createHost(), session) as ReadiumBoundSurface
            val attachment = attacher.attachments.single()
            val initial = session.state.value.locator!!
            assertEquals(
                "Фрагмент получает текущую позицию сеанса",
                ReadiumLocatorMapper.toReadium(initial),
                attachment.initialLocator,
            )
            assertEquals(
                "Фрагмент получает начальные настройки как EpubPreferences",
                EpubPreferences(fontSize = 1.0, theme = null),
                attachment.initialPreferences,
            )

            val beforeStep = session.state.value.locator!!
            assertTrue(session.goForward())
            val afterStep = session.state.value.locator!!
            assertTrue(beforeStep.anchor != afterStep.anchor)
            assertEquals(
                "Шаг двигает навигатор к следующей позиции",
                ReadiumLocatorMapper.toReadium(afterStep),
                attachment.goCalls.last(),
            )

            val steps = session.positionModel.steps
            val targetStep = steps[2]
            attachment.moveFromUi(targetStep)
            val observed = session.state.value
            assertEquals(
                "Наблюдение навигатора становится позицией сеанса",
                ReadiumLocatorMapper.encode(targetStep),
                (observed.locator!!.anchor as PositionAnchor.Flow).value,
            )
            assertEquals(2, session.positionModel.indexOf(targetStep))
            assertTrue(observed.canGoBackward)

            val anchorBeforeUpdate = observed.locator!!.anchor
            val progressBeforeUpdate = observed.progress
            session.update(
                RenderPreferences(
                    textScale = 1.5f,
                    theme = ReaderTheme.DARK,
                    fontFamily = "ignored",
                    lineHeight = 2f,
                    margins = 24f,
                ),
            )
            assertEquals(
                RenderPreferences(textScale = 1.5f, theme = ReaderTheme.DARK),
                session.state.value.preferences,
            )
            assertEquals(
                "Настройки применены к навигатору",
                EpubPreferences(fontSize = 1.5, theme = Theme.DARK),
                attachment.preferenceCalls.last(),
            )
            assertEquals(
                "После смены настроек позиция восстанавливается в навигаторе",
                targetStep,
                attachment.goCalls.last(),
            )
            assertEquals(
                "Смена настроек не меняет смысловой якорь",
                anchorBeforeUpdate,
                session.state.value.locator!!.anchor,
            )
            assertEquals(progressBeforeUpdate, session.state.value.progress)

            bound.close()
            assertTrue("Закрытие поверхности закрывает навигатор", attachment.closed)
            assertEquals(RenderState.Phase.READY, session.state.value.phase)

            val anchorAfterClose = session.state.value.locator!!.anchor
            attachment.moveFromUi(steps.last())
            assertEquals(
                "Позднее наблюдение закрытой поверхности игнорируется",
                anchorAfterClose,
                session.state.value.locator!!.anchor,
            )

            val rebound = binder.bind(createHost(), session) as ReadiumBoundSurface
            val secondAttachment = attacher.attachments.last()
            assertFalse("Новый навигатор ещё не закрыт", secondAttachment.closed)
            assertEquals(
                "Повторный bind восстанавливает смысловую позицию",
                ReadiumLocatorMapper.toReadium(session.state.value.locator!!),
                secondAttachment.initialLocator,
            )
            assertEquals(
                "Повторный bind передаёт актуальные настройки",
                EpubPreferences(fontSize = 1.5, theme = Theme.DARK),
                secondAttachment.initialPreferences,
            )
            rebound.close()
            assertTrue("Старый навигатор остаётся закрытым", attachment.closed)
            assertTrue("Закрытие повторной поверхности закрывает её навигатор", secondAttachment.closed)

            binder.bind(createHost(), session)
            val thirdAttachment = attacher.attachments.last()
            assertFalse(thirdAttachment.closed)
            session.close()
            assertTrue("Закрытие сеанса закрывает поверхность", thirdAttachment.closed)
            assertEquals(RenderState.Phase.CLOSED, session.state.value.phase)
        } finally {
            session.close()
        }
    }

    @Test
    fun binderRejectsForeignEngineAndClosedSession() = runBlocking {
        val attacher = RecordingNavigatorAttacher()
        val binder = ReadiumSurfaceBinder(attacher)
        val session = openSession()
        session.close()
        assertThrows(IllegalStateException::class.java) {
            binder.bind(createHost(), session)
        }

        val foreign = StubSession(io.github.psychocorn.reader.rendering.api.model.EngineId("other-engine"))
        assertThrows(IllegalArgumentException::class.java) {
            binder.bind(createHost(), foreign)
        }
        val impostor = StubSession(ReadiumEpubEngine.ENGINE_ID)
        assertThrows(IllegalArgumentException::class.java) {
            binder.bind(createHost(), impostor)
        }
        Unit
    }

    private suspend fun openSession(): ReadiumSession {
        val result = ReadiumEpubEngine(context).open(TestEpub.sourceFor(file))
        return (result as OpenResult.Opened).session as ReadiumSession
    }

    private fun createHost(): ReaderSurfaceHost {
        val container = FrameLayout(activity)
        return object : ReaderSurfaceHost {
            override val activity: FragmentActivity = this@ReadiumEpubContractTest.activity
            override val fragmentManager = this@ReadiumEpubContractTest.activity.supportFragmentManager
            override val container: FrameLayout = container
            override val viewLifecycleOwner: LifecycleOwner = this@ReadiumEpubContractTest.activity
        }
    }

    private inner class ContractFixture : RenderingContractFixture {
        private val attacher = RecordingNavigatorAttacher()
        override val engine: ReadiumEpubEngine = ReadiumEpubEngine(context)
        override val binder: RenderSurfaceBinder = ReadiumSurfaceBinder(attacher)

        override fun createSource(): DocumentSource = TestEpub.sourceFor(file)

        override fun createHost(): ReaderSurfaceHost = this@ReadiumEpubContractTest.createHost()

        override fun outOfRangeLocator(issued: Locator): Locator? {
            val readium = ReadiumLocatorMapper.toReadium(issued) ?: return null
            val invalid = readium.copy(
                locations = readium.locations.copy(position = 999_999),
            )
            return ReadiumLocatorMapper.fromReadium(issued.documentId, invalid)
        }
    }

    private class RecordingNavigatorAttacher : ReadiumNavigatorAttacher {
        val attachments = mutableListOf<RecordingAttachment>()

        override fun attach(
            host: ReaderSurfaceHost,
            session: ReadiumSession,
            initialLocator: ReadiumLocator?,
            initialPreferences: EpubPreferences,
        ): ReadiumNavigatorAttachment {
            val locator = requireNotNull(initialLocator) { "У готового сеанса должна быть позиция" }
            return RecordingAttachment(locator, initialPreferences).also { attachments += it }
        }
    }

    private class RecordingAttachment(
        initialLocator: ReadiumLocator,
        initialPreferences: EpubPreferences,
    ) : ReadiumNavigatorAttachment {
        private val locator = MutableStateFlow(initialLocator)
        override val currentLocator: StateFlow<ReadiumLocator> = locator
        val initialLocator: ReadiumLocator = initialLocator
        val initialPreferences: EpubPreferences = initialPreferences
        val goCalls = mutableListOf<ReadiumLocator>()
        val preferenceCalls = mutableListOf<EpubPreferences>()
        var closed: Boolean = false
            private set

        override fun go(locator: ReadiumLocator, animated: Boolean): Boolean {
            goCalls += locator
            this.locator.value = locator
            return true
        }

        override fun submitPreferences(preferences: EpubPreferences) {
            preferenceCalls += preferences
        }

        override fun close() {
            closed = true
        }

        /** Эмуляция жеста пользователя: навигатор сам меняет currentLocator. */
        fun moveFromUi(target: ReadiumLocator) {
            locator.value = target
        }
    }

    private class StubSession(override val engineId: io.github.psychocorn.reader.rendering.api.model.EngineId) :
        RenderSession {
        override val document = io.github.psychocorn.reader.rendering.api.model.RenderedDocument(
            descriptor = io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor(
                id = io.github.psychocorn.reader.rendering.api.model.DocumentId("stub"),
                displayName = "stub",
                format = io.github.psychocorn.reader.rendering.api.model.DocumentFormat.EPUB,
                sizeBytes = 0,
            ),
            title = "stub",
            authors = emptyList(),
            capabilities = io.github.psychocorn.reader.rendering.api.model.RenderCapabilities(
                layout = io.github.psychocorn.reader.rendering.api.model.LayoutKind.FLOW,
                navigation = emptySet(),
                toc = false,
                selection = false,
                search = false,
                zoom = emptySet(),
                appearance = emptySet(),
                pageJump = false,
                stepNavigation = false,
            ),
            toc = emptyList(),
        )
        override val state = MutableStateFlow(RenderState(phase = RenderState.Phase.READY))
        override val events: kotlinx.coroutines.flow.Flow<io.github.psychocorn.reader.rendering.api.session.RenderEvent> =
            kotlinx.coroutines.flow.emptyFlow()

        override suspend fun goTo(locator: Locator): io.github.psychocorn.reader.rendering.api.session.GoToResult =
            io.github.psychocorn.reader.rendering.api.session.GoToResult.Accepted

        override suspend fun goForward(): Boolean = false
        override suspend fun goBackward(): Boolean = false
        override suspend fun update(preferences: RenderPreferences) = Unit
        override fun close() = Unit
    }
}
