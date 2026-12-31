package io.github.psychocorn.reader

import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.psychocorn.reader.design.AppThemePresets
import io.github.psychocorn.reader.feature.reader.ReaderUiState
import io.github.psychocorn.reader.feature.reader.ReaderViewModel
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * Проверка настоящих MainActivity + ReaderFragment + ComposeView + FakeSurfaceBinder
 * под Robolectric: открытие фейка, реальная привязка поверхности, поворот
 * (recreate) без нового сеанса и освобождение ресурсов при закрытии Activity.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ReaderActivityRobolectricTest {
    @Test
    fun fakeDocumentBindsAndRecreateRebindsSameSessionAtSamePosition() {
        lateinit var viewModel: ReaderViewModel
        var themeViewModel: ReaderThemeViewModel? = null
        var initialActivity: MainActivity? = null
        var initialDecor: View? = null

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                idleMain()
                initialActivity = activity
                initialDecor = activity.window.decorView
                viewModel = ViewModelProvider(
                    activity,
                    ReaderViewModel.Factory(ReaderAssembly.registry),
                )[ReaderViewModel::class.java]
                themeViewModel = ViewModelProvider(activity)[ReaderThemeViewModel::class.java]
                assertEquals(AppThemePresets.StandardLight.id, themeViewModel.controller.state.value.selectedThemeId)
                viewModel.open(ReaderAssembly.createDemoSource(activity))
                idleMain()
            }

            val initialDecorView = checkNotNull(initialDecor)
            val ready = viewModel.uiState.value as? ReaderUiState.Ready
                ?: throw AssertionError("Ожидалось Ready, получено ${viewModel.uiState.value}")
            val expectedLightText = Color.rgb(0x1C, 0x1E, 0x24)
            val expectedDarkText = Color.rgb(0xF5, 0xF7, 0xFB)
            assertEquals("Демонстрационный документ", ready.title)
            assertEquals(
                "Демонстрационный документ (фейк)",
                ready.document.descriptor.displayName,
            )
            assertTrue("Поверхность должна быть встроена в настоящий Fragment-хост", containsPlaceholder(initialDecorView))
            val lightPlaceholder = checkNotNull(findPlaceholder(initialDecorView))
            assertEquals(
                "В светлой теме заглушка должна иметь тёмный текст",
                expectedLightText,
                lightPlaceholder.currentTextColor,
            )
            assertNotNull("Светлая заглушка должна иметь собственную плашку", lightPlaceholder.background)

            scenario.onActivity {
                idleMain()
                viewModel.goForward()
                idleMain()
            }
            val moved = viewModel.uiState.value as ReaderUiState.Ready
            assertEquals(
                PositionAnchor.Flow("fake-flow-1", "section-1", "position-1"),
                moved.locator?.anchor,
            )
            scenario.onActivity {
                idleMain()
                themeViewModel!!.controller.selectTheme(AppThemePresets.StandardDark.id)
                idleMain()
            }
            assertEquals(AppThemePresets.StandardDark.id, themeViewModel!!.controller.state.value.selectedThemeId)
            val darkPlaceholder = checkNotNull(findPlaceholder(initialDecorView))
            assertSame("Переключение темы должно перекрасить уже привязанную заглушку", lightPlaceholder, darkPlaceholder)
            assertEquals(
                "В тёмной теме та же заглушка должна стать светлой",
                expectedDarkText,
                darkPlaceholder.currentTextColor,
            )
            assertNotNull("Тёмная заглушка должна иметь собственную плашку", darkPlaceholder.background)

            scenario.recreate()
            var recreatedActivity: MainActivity? = null
            scenario.onActivity { activity ->
                idleMain()
                recreatedActivity = activity
            }
            val secondActivity = checkNotNull(recreatedActivity)
            assertNotSame("recreate должен создать новую Activity", initialActivity, secondActivity)
            val recreatedViewModel = ViewModelProvider(
                secondActivity,
                ReaderViewModel.Factory(ReaderAssembly.registry),
            )[ReaderViewModel::class.java]
            assertSame("ViewModel и сеанс должны пережить пересоздание Activity", viewModel, recreatedViewModel)
            val recreatedThemeViewModel = ViewModelProvider(secondActivity)[ReaderThemeViewModel::class.java]
            assertSame("Контроллер оформления должен пережить пересоздание Activity", themeViewModel, recreatedThemeViewModel)
            assertEquals(
                "Выбранная тема оболочки должна сохраниться после recreate",
                AppThemePresets.StandardDark.id,
                recreatedThemeViewModel.controller.state.value.selectedThemeId,
            )
            assertTrue("Новая поверхность должна быть привязана после recreate", containsPlaceholder(secondActivity.window.decorView))
            assertFalse("Старая поверхность должна быть отвязана при уничтожении View", containsPlaceholder(initialDecorView))
            val recreatedPlaceholder = checkNotNull(findPlaceholder(secondActivity.window.decorView))
            assertNotSame("После recreate должна быть создана новая заглушка", lightPlaceholder, recreatedPlaceholder)
            assertEquals(
                "Новая заглушка после recreate должна сразу соответствовать тёмной теме",
                expectedDarkText,
                recreatedPlaceholder.currentTextColor,
            )
            assertNotNull("Новая заглушка после recreate должна иметь собственную плашку", recreatedPlaceholder.background)
            val afterRecreate = recreatedViewModel.uiState.value as ReaderUiState.Ready
            assertEquals(
                "Смысловая позиция должна сохраниться после перепривязки",
                PositionAnchor.Flow("fake-flow-1", "section-1", "position-1"),
                afterRecreate.locator?.anchor,
            )

            scenario.onActivity {
                idleMain()
                recreatedViewModel.goForward()
                idleMain()
            }
            val next = recreatedViewModel.uiState.value as ReaderUiState.Ready
            assertEquals(
                PositionAnchor.Flow("fake-flow-1", "section-2", "position-2"),
                next.locator?.anchor,
            )
        }

        assertNotNull(viewModel)
        assertEquals("Закрытие Activity должно очистить ViewModel и вернуть Idle", ReaderUiState.Idle, viewModel.uiState.value)
    }

    @Test
    fun menuAutoHidesByTimerAndToggleResizesComposeHost() {
        lateinit var viewModel: ReaderViewModel

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                idleMain()
                viewModel = ViewModelProvider(
                    activity,
                    ReaderViewModel.Factory(ReaderAssembly.registry),
                )[ReaderViewModel::class.java]
                val composeView = checkNotNull(findComposeView(activity.window.decorView))
                assertTrue("Меню должно стартовать раскрытым", viewModel.menuExpanded.value)
                assertEquals(
                    "В раскрытом виде Compose-хост занимает весь экран",
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    composeView.layoutParams.height,
                )
                assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, composeView.layoutParams.width)

                shadowOf(Looper.getMainLooper()).idleFor(3_000, TimeUnit.MILLISECONDS)
                idleMain()
                assertFalse("Через 3 секунды бездействия меню должно свернуться", viewModel.menuExpanded.value)
                // Хост сжимается только после exit-анимации, поэтому даём
                // Compose-часам завершить анимационное окно.
                shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
                idleMain()
                assertEquals(
                    "В свёрнутом виде Compose-хост занимает только область кнопки",
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    composeView.layoutParams.height,
                )
                assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, composeView.layoutParams.width)

                viewModel.toggleMenu()
                idleMain()
                shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
                idleMain()
                assertTrue(viewModel.menuExpanded.value)
                assertEquals(
                    "После раскрытия хост снова занимает весь экран",
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    composeView.layoutParams.height,
                )
                assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, composeView.layoutParams.width)
            }
        }
    }

    private fun idleMain() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun containsPlaceholder(root: View): Boolean {
        return findPlaceholder(root) != null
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

    private fun findPlaceholder(root: View): TextView? {
        if (root is TextView && root.text?.toString()?.startsWith("Фейковая поверхность") == true) {
            return root
        }
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                val nested = findPlaceholder(root.getChildAt(index))
                if (nested != null) return nested
            }
        }
        return null
    }

}
