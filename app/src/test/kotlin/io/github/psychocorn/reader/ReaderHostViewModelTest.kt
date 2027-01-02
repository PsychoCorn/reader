package io.github.psychocorn.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * Логика доставки ACTION_VIEW в MainActivity: запрос обрабатывается один раз,
 * не повторяется после поворота с тем же Intent, но новый onNewIntent — даже
 * с тем же URI — обслуживается снова. Пока FragmentManager сохраняет
 * состояние, запрос ждёт onResume и не теряется.
 */
class ReaderHostViewModelTest {
    private val first = ExternalOpenRequest("content://docs/first.md", "text/markdown")
    private val second = ExternalOpenRequest("content://docs/second.md", "text/markdown")

    @Test
    fun coldStartRequestIsDeliveredOnceAndNotRepeatedForSameIntentAfterRotation() {
        val host = ReaderHostViewModel()
        host.queueExternalOnCreate(first)
        assertEquals(first, host.pendingExternalOpen)

        assertSame(first, host.takeExternalForDelivery(stateSaved = false))
        assertNull(host.pendingExternalOpen)
        assertEquals(first.key, host.lastHandledExternalKey)
        assertNull("Повторный вызов не должен открывать тот же запрос", host.takeExternalForDelivery(false))

        // Поворот/пересоздание Activity с тем же исходным Intent: ViewModel
        // пережил пересоздание и уже обработал этот ключ.
        host.queueExternalOnCreate(first)
        assertNull("После поворота тот же ACTION_VIEW не открывается заново", host.takeExternalForDelivery(false))
    }

    @Test
    fun processDeathWithFreshViewModelRedeliversExternalIntent() {
        val oldHost = ReaderHostViewModel()
        oldHost.queueExternalOnCreate(first)
        oldHost.takeExternalForDelivery(false)

        val freshHost = ReaderHostViewModel()
        freshHost.queueExternalOnCreate(first)
        assertEquals(first, freshHost.takeExternalForDelivery(false))
    }

    @Test
    fun newIntentIsAlwaysQueuedIncludingSameUriAndDifferentMime() {
        val host = ReaderHostViewModel()
        host.queueExternalOnCreate(first)
        host.takeExternalForDelivery(false)

        host.queueExternalOnNewIntent(first)
        assertSame(first, host.takeExternalForDelivery(false))

        val sameUriOtherMime = first.copy(mimeType = "text/plain")
        host.queueExternalOnNewIntent(sameUriOtherMime)
        assertEquals(sameUriOtherMime, host.takeExternalForDelivery(false))
        assertEquals(sameUriOtherMime.key, host.lastHandledExternalKey)
    }

    @Test
    fun requestWaitsWhenFragmentManagerStateIsSavedAndIsNotLost() {
        val host = ReaderHostViewModel()
        host.queueExternalOnNewIntent(first)

        assertNull(host.takeExternalForDelivery(stateSaved = true))
        assertEquals("Запрос должен остаться до onResume", first, host.pendingExternalOpen)
        assertNull(host.lastHandledExternalKey)

        assertSame(first, host.takeExternalForDelivery(stateSaved = false))
        assertNull(host.pendingExternalOpen)
    }

    @Test
    fun laterColdStartIntentReplacesUnconsumedOneUnlessItIsSameHandledRequest() {
        val host = ReaderHostViewModel()
        host.queueExternalOnCreate(first)
        host.queueExternalOnCreate(second)
        assertSame(second, host.takeExternalForDelivery(false))
    }
}
