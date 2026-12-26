package io.github.psychocorn.reader

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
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
                viewModel.open(ReaderAssembly.createDemoSource(activity))
                idleMain()
            }

            val ready = viewModel.uiState.value as? ReaderUiState.Ready
                ?: throw AssertionError("Ожидалось Ready, получено ${viewModel.uiState.value}")
            assertEquals("Демонстрационный документ", ready.title)
            assertEquals(
                "Демонстрационный документ (фейк)",
                ready.document.descriptor.displayName,
            )
            assertTrue("Поверхность должна быть встроена в настоящий Fragment-хост", containsPlaceholder(initialDecor!!))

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
            assertTrue("Новая поверхность должна быть привязана после recreate", containsPlaceholder(secondActivity.window.decorView))
            assertFalse("Старая поверхность должна быть отвязана при уничтожении View", containsPlaceholder(initialDecor))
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

    private fun idleMain() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun containsPlaceholder(root: View): Boolean {
        if (root is TextView && root.text?.toString()?.startsWith("Фейковая поверхность") == true) {
            return true
        }
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                if (containsPlaceholder(root.getChildAt(index))) return true
            }
        }
        return false
    }
}
