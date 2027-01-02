package io.github.psychocorn.reader.platform.documents

import android.content.Context
import android.content.pm.PackageManager

/**
 * Общий способ узнать authority FileProvider приложения. Используется и
 * временными сеансовыми копиями, и управляемыми файлами библиотеки.
 */
object DocumentFileProvider {
    fun authority(context: Context): String {
        val appContext = context.applicationContext
        return try {
            val providers = appContext.packageManager
                .getPackageInfo(appContext.packageName, PackageManager.GET_PROVIDERS)
                .providers
                ?.filter { it.authority?.endsWith(DocumentOpener.AUTHORITY_SUFFIX) == true }
            providers?.firstOrNull()?.authority ?: (appContext.packageName + DocumentOpener.AUTHORITY_SUFFIX)
        } catch (_: Exception) {
            appContext.packageName + DocumentOpener.AUTHORITY_SUFFIX
        }
    }
}
