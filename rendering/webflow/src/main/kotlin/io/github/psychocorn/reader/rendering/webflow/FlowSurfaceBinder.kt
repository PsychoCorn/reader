package io.github.psychocorn.reader.rendering.webflow

import android.annotation.SuppressLint
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.surface.BoundSurface
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder
import java.io.ByteArrayInputStream
import java.io.FileInputStream
import java.io.InputStream
import java.security.SecureRandom
import org.json.JSONArray
import org.json.JSONObject

/**
 * Общий binder потоковых WebView-форматов (DOCX, FB2, HTML, TXT).
 *
 * Безопасность: shell и вендорные скрипты отдаются только с внутреннего
 * https-origin через [WebViewAssetLoader]; содержимое — по одноразовому токену;
 * сеть и file/content-загрузки блокируются, обмен идёт через origin-bound
 * WebMessageListener без `addJavascriptInterface`, внешние ссылки не открываются
 * автоматически, а только публикуются событием.
 */
class FlowSurfaceBinder(
    override val engineId: EngineId,
) : RenderSurfaceBinder {
    override fun bind(host: ReaderSurfaceHost, session: RenderSession): BoundSurface {
        if (session.engineId != engineId) {
            throw IllegalArgumentException(
                "Binder ${engineId.value} не обслуживает движок ${session.engineId.value}",
            )
        }
        val flowSession = session as? FlowSession
            ?: throw IllegalArgumentException("Ожидался FlowSession для ${engineId.value}")
        val surface = WebFlowBoundSurface(host, flowSession)
        flowSession.attachSurface(surface)
        try {
            surface.attach()
        } catch (error: Throwable) {
            surface.close()
            throw error
        }
        return surface
    }

    companion object {
        const val HOST: String = "appassets.androidplatform.net"
        const val BRIDGE_NAME: String = "ReaderBridge"
        const val READER_URL: String = "https://appassets.androidplatform.net/reader/index.html"
    }
}

private class WebFlowBoundSurface(
    private val host: ReaderSurfaceHost,
    private val session: FlowSession,
) : BoundSurface, FlowSurface {
    private val handler = Handler(Looper.getMainLooper())
    private val token: String = generateToken()
    private val lock = Any()

    @Volatile
    private var closed: Boolean = false

    private var webView: WebView? = null
    private var started: Boolean = false
    @Volatile
    private var server: WebViewAssetLoader? = null

    @SuppressLint("SetJavaScriptEnabled")
    fun attach() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            // Старый WebView без origin-bound моста: не используем небезопасный
            // addJavascriptInterface и честно сообщаем об отсутствии движка.
            session.fail(RenderFailure.EngineUnavailable)
            return
        }
        val context = host.container.context
        val view = WebView(context)
        val assets = buildServer(context)
        server = assets
        view.setBackgroundColor(Color.TRANSPARENT)
        view.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        view.isVerticalScrollBarEnabled = true
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            databaseEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            loadsImagesAutomatically = true
            blockNetworkImage = true
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                @Suppress("DEPRECATION")
                forceDark = WebSettings.FORCE_DARK_OFF
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                safeBrowsingEnabled = true
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onJsAlert(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult?): Boolean {
                result?.cancel()
                return true
            }

            override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult?): Boolean {
                result?.cancel()
                return true
            }

            override fun onJsPrompt(
                view: WebView?,
                url: String?,
                message: String?,
                defaultValue: String?,
                result: android.webkit.JsPromptResult?,
            ): Boolean {
                result?.cancel()
                return true
            }
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                intercept(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                // Внутри WebView остаётся только сама оболочка. Same-origin
                // ссылка на локальный файл (например, chapter.docx рядом с
                // документом) не должна молча подменяться загрузкой shell.
                if (isReaderShellUrl(url)) return false
                session.onExternalLink(url.toString())
                return true
            }

            override fun onPageFinished(view: WebView, url: String?) = Unit
        }
        WebViewCompat.addWebMessageListener(
            view,
            FlowSurfaceBinder.BRIDGE_NAME,
            setOf("https://${FlowSurfaceBinder.HOST}"),
            object : WebViewCompat.WebMessageListener {
                override fun onPostMessage(
                    webView: WebView,
                    message: WebMessageCompat,
                    sourceOrigin: Uri,
                    isMainFrame: Boolean,
                    replyProxy: JavaScriptReplyProxy,
                ) {
                    if (!isMainFrame) return
                    if (sourceOrigin.scheme != "https" || sourceOrigin.host != FlowSurfaceBinder.HOST) return
                    val data = message.data ?: return
                    handleMessage(data)
                }
            },
        )
        synchronized(lock) {
            if (closed) {
                view.destroy()
                return
            }
            webView = view
        }
        host.container.addView(view)
        view.loadUrl(FlowSurfaceBinder.READER_URL)
    }

    private fun buildServer(context: android.content.Context): WebViewAssetLoader =
        WebViewAssetLoader.Builder()
            .setDomain(FlowSurfaceBinder.HOST)
            .addPathHandler("/doc/", DocPathHandler())
            // URL /reader/index.html соответствует asset reader/index.html:
            // путь "/doc/" перехватывается раньше, остальное отдаётся из assets
            // без дополнительного префикса (AssetsPathHandler сам убирает
            // ведущий слеш и открывает путь относительно assets/).
            .addPathHandler("/", WebViewAssetLoader.AssetsPathHandler(context))
            .build()

    private inner class DocPathHandler : WebViewAssetLoader.PathHandler {
        override fun handle(path: String): WebResourceResponse? {
            val normalized = path.removePrefix("/").substringBefore('?')
            if (normalized != "$token/content") return notFound()
            return try {
                val headers = mapOf("Cache-Control" to "no-store")
                if (session.content.kind == FlowContentKind.HTML) {
                    WebResourceResponse(
                        "text/html",
                        "utf-8",
                        200,
                        "OK",
                        headers,
                        ByteArrayInputStream(session.content.htmlBody.toByteArray(Charsets.UTF_8)),
                    )
                } else {
                    val file = session.sourceFile
                    if (!file.isFile) {
                        notFound()
                    } else {
                        WebResourceResponse(
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                            null,
                            200,
                            "OK",
                            headers,
                            FileInputStream(file),
                        )
                    }
                }
            } catch (_: Exception) {
                notFound()
            }
        }
    }

    private fun intercept(uri: Uri): WebResourceResponse? {
        if (uri.scheme.equals("https", ignoreCase = true) && uri.host.equals(FlowSurfaceBinder.HOST, ignoreCase = true)) {
            return server?.shouldInterceptRequest(uri) ?: forbidden()
        }
        val scheme = uri.scheme?.lowercase()
        return if (scheme == "http" || scheme == "https" || scheme == "file" || scheme == "content") {
            forbidden()
        } else {
            null
        }
    }

    private fun forbidden(): WebResourceResponse =
        WebResourceResponse(
            "text/plain",
            "utf-8",
            403,
            "Forbidden",
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(ByteArray(0)),
        )

    private fun notFound(): WebResourceResponse =
        WebResourceResponse(
            "text/plain",
            "utf-8",
            404,
            "Not Found",
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(ByteArray(0)),
        )

    private fun handleMessage(raw: String) {
        val json = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return
        }
        when (json.optString("type")) {
            "ready" -> handler.post {
                if (!isClosed()) {
                    started = true
                    sendStart()
                }
            }

            "position" -> {
                if (json.optString("source") == "user") {
                    session.onUserPosition(json.optInt("blockIndex", 0), json.optInt("charOffset", 0))
                }
            }

            "blocks" -> {
                val array = json.optJSONArray("blocks") ?: return
                val texts = ArrayList<String>(array.length())
                for (index in 0 until array.length()) {
                    texts += array.optString(index, "")
                }
                session.onRuntimeBlocks(texts)
            }

            "link" -> flowLinkFromMessage(json)?.let(session::onExternalLink)

            "selection" -> session.onSelectionChanged(
                text = json.optString("text", ""),
                range = selectionRangeFrom(json.optJSONObject("range")),
            )

            "error" -> session.onBridgeError(json.optString("message", ""))

            else -> Unit
        }
    }

    private fun sendStart() {
        val model = session.content
        val position = session.positionSnapshot()
        val payload = JSONObject().apply {
            put("type", "start")
            put("mode", if (model.kind == FlowContentKind.DOCX) "docx" else "html")
            put("contentUrl", "https://${FlowSurfaceBinder.HOST}/doc/$token/content")
            put("blockCount", session.blocksSnapshot().size)
            put(
                "enhancements",
                JSONArray().apply {
                    model.enhancements.forEach { put(it.name.lowercase()) }
                },
            )
            put(
                "anchor",
                JSONObject().apply {
                    put("blockIndex", position.blockIndex)
                    put("charOffset", position.charOffset)
                },
            )
            put("preferences", preferencesJson(session.preferencesSnapshot()))
        }
        evaluate(payload)
    }

    private fun preferencesJson(preferences: RenderPreferences): JSONObject = JSONObject().apply {
        put("textScale", preferences.textScale.toDouble())
        put("theme", preferences.theme.name)
        put("fontFamily", preferences.fontFamily ?: JSONObject.NULL)
        put("lineHeight", preferences.lineHeight?.toDouble() ?: JSONObject.NULL)
        put("margins", preferences.margins?.toDouble() ?: JSONObject.NULL)
    }

    private fun evaluate(payload: JSONObject) {
        val view = synchronized(lock) { if (closed) null else webView } ?: return
        val literal = payload.toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        view.evaluateJavascript("window.__readerReceive && window.__readerReceive($literal);", null)
    }

    override fun onCommandPosition(position: FlowPosition) {
        if (!started || isClosed()) return
        handler.post {
            if (started && !isClosed()) {
                evaluate(
                    JSONObject().apply {
                        put("type", "goTo")
                        put("blockIndex", position.blockIndex)
                        put("charOffset", position.charOffset)
                    },
                )
            }
        }
    }

    override fun onPreferencesChanged(preferences: RenderPreferences) {
        if (!started || isClosed()) return
        handler.post {
            if (started && !isClosed()) {
                evaluate(
                    JSONObject().apply {
                        put("type", "preferences")
                        put("preferences", preferencesJson(preferences))
                    },
                )
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
        }
        session.detachSurface(this)
        val cleanup = {
            val view = synchronized(lock) {
                val current = webView
                webView = null
                current
            }
            if (view != null) {
                try {
                    view.stopLoading()
                    WebViewCompat.removeWebMessageListener(view, FlowSurfaceBinder.BRIDGE_NAME)
                } catch (_: Exception) {
                    // WebView мог уже быть уничтожен системой.
                }
                try {
                    (view.parent as? ViewGroup)?.removeView(view)
                } catch (_: Exception) {
                }
                try {
                    view.destroy()
                } catch (_: Exception) {
                }
            }
            server = null
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            cleanup()
        } else {
            handler.post(cleanup)
        }
    }

    private fun isClosed(): Boolean = closed

    private fun generateToken(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

/**
 * Разбирает сообщение моста `{"type":"link","url":"…"}` и сразу применяет
 * политику ссылок. Относительный путь и `file:`/`content:` сохраняются,
 * `javascript:`, `data:`, `blob:`, `intent:` и protocol-relative отклоняются.
 */
internal fun flowLinkFromMessage(message: JSONObject): String? {
    if (message.optString("type") != "link") return null
    return FlowLinkPolicy.sanitizeExternalLink(message.optString("url", ""))
}

/**
 * Только точный адрес стартовой оболочки считается внутренней навигацией.
 * Остальные same-origin адреса (включая относительные ссылки, разрешённые
 * WebView в `https://appassets.androidplatform.net/...`) уходят в обработку
 * ссылок, а не загружаются вместо документа.
 */
internal fun isReaderShellUrl(uri: Uri): Boolean =
    uri.scheme.equals("https", ignoreCase = true) &&
        uri.host.equals(FlowSurfaceBinder.HOST, ignoreCase = true) &&
        uri.encodedPath == "/reader/index.html" &&
        uri.encodedQuery == null &&
        uri.encodedFragment == null

/**
 * Читает необязательный диапазон из поля `range` сообщения моста `selection`:
 * `{startBlockIndex, startCharOffset, endBlockIndex, endCharOffset}`.
 *
 * Возвращает null, если поля нет или хотя бы одна координата отсутствует либо
 * не является целым числом. Границы блоков и порядок концов проверяет
 * [FlowSession.onSelectionChanged].
 */
internal fun selectionRangeFrom(raw: JSONObject?): FlowSelectionRange? {
    if (raw == null) return null
    val startBlock = raw.intOrNull("startBlockIndex") ?: return null
    val startOffset = raw.intOrNull("startCharOffset") ?: return null
    val endBlock = raw.intOrNull("endBlockIndex") ?: return null
    val endOffset = raw.intOrNull("endCharOffset") ?: return null
    return FlowSelectionRange(
        start = FlowPosition(startBlock, startOffset),
        end = FlowPosition(endBlock, endOffset),
    )
}

private fun JSONObject.intOrNull(name: String): Int? = when (val value = opt(name)) {
    is Int -> value
    is Long -> if (value >= Int.MIN_VALUE.toLong() && value <= Int.MAX_VALUE.toLong()) value.toInt() else null
    else -> null
}
