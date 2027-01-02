package io.github.psychocorn.reader

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * Проверка анимации меню в настоящем Activity + Fragment + ComposeView
 * (тестовый Android-хост с фейковым реестром, без нативного SQLite-драйвера):
 * при сворачивании Compose-хост уменьшается до области кнопки, но сама
 * кнопка не должна уезжать из правого верхнего угла.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
@Suppress("DEPRECATION")
class ReaderMenuHostRobolectricTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun cornerButtonStaysAtRightDuringCloseAnimationWithRealHost() {
        val controller = Robolectric.buildActivity(TestReaderHostActivity::class.java).setup()
        try {
            val activity = controller.get()
            compose.waitForIdle()
            var composeView: ComposeView? = null
            composeView = findComposeView(activity.window.decorView)
            val host = checkNotNull(composeView)
            val expandedRootWidth = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
            assertTrue(host.layoutParams.width == ViewGroup.LayoutParams.MATCH_PARENT)
            compose.onNodeWithText("Оформление").assertIsDisplayed()
            compose.onNodeWithContentDescription("Открыть меню").assertDoesNotExist()

            compose.mainClock.autoAdvance = false
            compose.onRoot().performTouchInput {
                click(Offset(width / 2f, height - 10f))
            }
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(80)
            compose.waitForIdle()

            val midRootWidth = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
            assertTrue(
                "Пока панель ещё исчезает, ComposeView должен оставаться полноэкранным, " +
                    "чтобы кнопка не смещалась",
                host.layoutParams.width == ViewGroup.LayoutParams.MATCH_PARENT,
            )
            assertTrue(
                "Корень во время exit-анимации ещё должен быть широким: " +
                    "expanded=$expandedRootWidth, mid=$midRootWidth, params=${host.layoutParams.width}",
                midRootWidth >= expandedRootWidth * 0.95f,
            )
            assertTrue(
                "Кнопка не должна появляться, пока панель ещё закрывается",
                runCatching {
                    compose.onNodeWithContentDescription("Открыть меню").fetchSemanticsNode()
                }.isFailure,
            )

            compose.mainClock.advanceTimeBy(300)
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            val finalRootWidth = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
            val finalButton = compose.onNodeWithContentDescription("Открыть меню")
                .fetchSemanticsNode().boundsInRoot
            assertTrue(
                "После окончания exit-анимации хост должен сжаться до кнопки",
                host.layoutParams.width == ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            assertTrue(
                "После exit-анимации корень должен сжаться до области кнопки",
                finalRootWidth < expandedRootWidth * 0.5f,
            )
            assertTrue(
                    "После закрытия кнопка должна остаться справа: " +
                    "root=$finalRootWidth, button=[${finalButton.left}, ${finalButton.right}], " +
                    "params=${host.layoutParams.width}, " +
                    "gravity=${(host.layoutParams as FrameLayout.LayoutParams).gravity}",
                finalButton.right > finalRootWidth * 0.8f,
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun findComposeView(root: View): ComposeView? {
        if (root is ComposeView) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                val nested = findComposeView(root.getChildAt(index))
                if (nested != null) return nested
            }
        }
        return null
    }
}
