package io.github.psychocorn.reader

import android.app.Application

/**
 * Держит один граф библиотеки на процесс: Activity пересоздаётся при
 * повороте, а очередь файлов/lease и соединение с БД должны пережить её.
 */
class ReaderApplication : Application() {
    val libraryGraph: LibraryGraph by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ReaderAssembly.library(this)
    }
}
