package io.github.psychocorn.reader

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Манифест должен предлагать reader в системном выборе приложения для всех
 * поддерживаемых форматов, приходящих извне как ACTION_VIEW.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ExternalOpenIntentFilterTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val packageManager: PackageManager = context.packageManager
    private val ourPackage: String = context.packageName

    @Test
    fun knownMimeTypesOfAllSupportedFormatsResolveToMainActivity() {
        val types = listOf(
            "application/pdf",
            "application/epub+zip",
            "application/x-fictionbook+xml",
            "application/fb2+xml",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "text/html",
            "application/xhtml+xml",
            "text/plain",
            "text/markdown",
            "text/x-markdown",
        )
        for (type in types) {
            val intent = viewIntent("content://com.example.files/document/opaque-id", type)
            assertTrue(
                "reader должен предлагаться для MIME $type",
                resolvesToReader(intent),
            )
        }
    }

    @Test
    fun genericOctetStreamIsMatchedBySupportedFileExtensionInPath() {
        val names = listOf(
            "sample.pdf",
            "sample.epub",
            "sample.fb2",
            "sample.docx",
            "sample.html",
            "sample.htm",
            "sample.xhtml",
            "sample.txt",
            "sample.md",
            "sample.markdown",
            "sample.mdown",
            "sample.mkd",
        )
        for (name in names) {
            val encoded = Uri.encode("primary:Download/$name")
            val content = viewIntent(
                "content://com.android.externalstorage.documents/document/$encoded",
                "application/octet-stream",
            )
            assertTrue(
                "reader должен предлагаться для octet-stream $name",
                resolvesToReader(content),
            )
        }
    }

    @Test
    fun contentIntentWithoutMimeTypeResolvesBySupportedExtension() {
        for (name in listOf("sample.pdf", "sample.epub", "sample.fb2", "sample.docx", "sample.md", "sample.txt")) {
            val content = Intent(
                Intent.ACTION_VIEW,
                Uri.parse(
                    "content://com.android.externalstorage.documents/document/" +
                        Uri.encode("primary:Download/$name"),
                ),
            )
            assertTrue("content-URI без MIME должен предлагать reader: $name", resolvesToReader(content))
        }
    }

    @Test
    fun fileUriIsOfferedWhenProviderSuppliesKnownMimeType() {
        for ((name, type) in listOf(
            "sample.pdf" to "application/pdf",
            "sample.fb2" to "application/x-fictionbook+xml",
            "sample.docx" to
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "sample.md" to "text/markdown",
            "sample.txt" to "text/plain",
        )) {
            val file = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse("file:///sdcard/Download/$name"), type)
            }
            assertTrue("file-URI с известным MIME должен предлагать reader: $name", resolvesToReader(file))
        }
    }

    @Test
    fun unsupportedMimeOrExtensionDoesNotResolveToReader() {
        assertFalse(
            resolvesToReader(viewIntent("content://com.example.files/document/opaque", "image/png")),
        )
        assertFalse(
            resolvesToReader(viewIntent("content://com.example.files/document/opaque", "application/zip")),
        )
        val zip = viewIntent(
            "content://com.android.externalstorage.documents/document/" +
                Uri.encode("primary:Download/archive.zip"),
            "application/octet-stream",
        )
        assertFalse("Чужое расширение при octet-stream не должно матчиться", resolvesToReader(zip))
        assertFalse(
            "Android не применяет pathPattern к file-URI, поэтому octet-stream сюда не регистрируется",
            resolvesToReader(
                viewIntent("file:///sdcard/Download/archive.zip", "application/octet-stream"),
            ),
        )
        assertFalse(resolvesToReader(Intent(Intent.ACTION_VIEW, Uri.parse("file:///sdcard/archive.zip"))))
    }

    private fun viewIntent(uri: String, mimeType: String): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(uri), mimeType)
            addCategory(Intent.CATEGORY_DEFAULT)
            addCategory(Intent.CATEGORY_BROWSABLE)
        }

    private fun resolvesToReader(intent: Intent): Boolean {
        val resolved = packageManager.queryIntentActivities(
            intent,
            PackageManager.MATCH_DEFAULT_ONLY,
        )
        return resolved.any { info ->
            info.activityInfo.packageName == ourPackage &&
                info.activityInfo.name == MainActivity::class.java.name
        }
    }
}
