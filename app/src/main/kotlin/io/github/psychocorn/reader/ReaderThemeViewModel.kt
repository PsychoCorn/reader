package io.github.psychocorn.reader

import androidx.lifecycle.ViewModel
import io.github.psychocorn.reader.design.AppThemeController

/**
 * Держит контроллер оформления оболочки в ViewModelStore Activity, чтобы
 * выбранные тема, шрифт, фон и стекло переживали поворот экрана. Между
 * холодными запусками процесса настройки пока не сохраняются.
 */
class ReaderThemeViewModel : ViewModel() {
    val controller: AppThemeController = AppThemeController()
}
