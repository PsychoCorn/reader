package io.github.psychocorn.reader.feature.reader

data class MenuAutoHideOption(
    val millis: Long,
    val label: String,
)

/**
 * Настройки поведения сворачиваемого меню оболочки.
 *
 * Таймер отсчитывает время без взаимодействия с раскрытым меню. Ноль —
 * «никогда»; касание вне панели скрывает меню сразу, независимо от задержки.
 */
object ReaderMenuSettings {
    const val NEVER_MILLIS: Long = 0L
    const val DEFAULT_AUTO_HIDE_MILLIS: Long = 3_000L
    const val MAX_AUTO_HIDE_MILLIS: Long = 60_000L

    val autoHideOptions: List<MenuAutoHideOption> = listOf(
        MenuAutoHideOption(NEVER_MILLIS, "Никогда"),
        MenuAutoHideOption(1_000L, "1 секунда"),
        MenuAutoHideOption(DEFAULT_AUTO_HIDE_MILLIS, "3 секунды"),
        MenuAutoHideOption(5_000L, "5 секунд"),
        MenuAutoHideOption(10_000L, "10 секунд"),
    )

    fun isValidAutoHideMillis(value: Long): Boolean = value in NEVER_MILLIS..MAX_AUTO_HIDE_MILLIS

    fun labelFor(value: Long): String =
        autoHideOptions.firstOrNull { it.millis == value }?.label
            ?: if (value == NEVER_MILLIS) "Никогда" else "${value / 1000.0} с"
}
