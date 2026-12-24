package com.example

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Base64
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import com.example.bridge.OpenAiStreamClient
import com.example.bridge.SaraBridge
import com.example.data.KeyVault
import com.example.data.SaraDatabase
import com.example.data.SaraRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )

        val db = SaraDatabase.getInstance(applicationContext)
        val repository = SaraRepository(applicationContext, db.saraDao(), KeyVault(applicationContext))
        val streamClient = OpenAiStreamClient()

        setContent {
            val context = LocalContext.current
            val scope = rememberCoroutineScope()
            val systemDark = isSystemInDarkTheme()
            val density = LocalDensity.current

            var themeMode by remember { mutableStateOf(repository.getPreferences().themeMode) }
            val resolvedDark = when (themeMode) {
                "dark" -> true
                "light" -> false
                else -> systemDark
            }

            var webViewRef by remember { mutableStateOf<WebView?>(null) }
            var pageLoaded by remember { mutableStateOf(false) }
            var modalOpen by remember { mutableStateOf(false) }

            val statusTopPx = WindowInsets.statusBars.getTop(density)
            val navBottomPx = WindowInsets.navigationBars.getBottom(density)
            val imeBottomPx = WindowInsets.ime.getBottom(density)

            // Adjust system bar icon luminance dynamically with adaptive theme
            LaunchedEffect(resolvedDark) {
                val barStyle = if (resolvedDark) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
            }

            var bridgeRef by remember { mutableStateOf<SaraBridge?>(null) }

            // Zero-permission Android Photo Picker
            val imagePicker = rememberLauncherForActivityResult(
                ActivityResultContracts.PickVisualMedia()
            ) { uri ->
                if (uri != null) {
                    scope.launch {
                        val att = withContext(Dispatchers.IO) { readImageAttachment(context, uri) }
                        if (att != null) {
                            bridgeRef?.emitAttachment(att)
                        } else {
                            bridgeRef?.emitEvent(
                                "toast",
                                JSONObject().apply {
                                    put("message", "Could not load image")
                                    put("kind", "error")
                                },
                            )
                        }
                    }
                }
            }

            // Zero-permission Storage Access Framework document picker
            val docPicker = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocument()
            ) { uri ->
                if (uri != null) {
                    scope.launch {
                        val att = withContext(Dispatchers.IO) { readTextAttachment(context, uri) }
                        if (att != null) {
                            bridgeRef?.emitAttachment(att)
                        } else {
                            bridgeRef?.emitEvent(
                                "toast",
                                JSONObject().apply {
                                    put("message", "Could not read text file")
                                    put("kind", "error")
                                },
                            )
                        }
                    }
                }
            }

            val bridge = remember {
                SaraBridge(
                    context = applicationContext,
                    repository = repository,
                    streamClient = streamClient,
                    getWebView = { webViewRef },
                    onThemeChanged = { mode ->
                        runOnUiThread { themeMode = mode }
                    },
                    onRequestImagePicker = {
                        runOnUiThread {
                            runCatching {
                                imagePicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            }
                        }
                    },
                    onRequestDocumentPicker = {
                        runOnUiThread {
                            runCatching {
                                docPicker.launch(
                                    arrayOf(
                                        "text/*",
                                        "application/json",
                                        "application/xml",
                                        "application/javascript",
                                        "application/x-yaml",
                                    )
                                )
                            }
                        }
                    },
                    onModalStateChanged = { isOpen ->
                        runOnUiThread { modalOpen = isOpen }
                    },
                ).also { bridgeRef = it }
            }

            DisposableEffect(Unit) {
                onDispose {
                    bridge.dispose()
                }
            }

            BackHandler(enabled = modalOpen) {
                bridge.emitBackPressed()
            }

            val bgFallback = if (resolvedDark) ComposeColor(0xFF06080E) else ComposeColor(0xFFF4F6FB)
            val webViewLabel = context.getString(R.string.webview_content_description)

            // Push live safe-area insets & system theme into CSS vars
            LaunchedEffect(pageLoaded, statusTopPx, navBottomPx, imeBottomPx, systemDark) {
                if (pageLoaded) {
                    val topDp = with(density) { statusTopPx.toDp().value }
                    val navDp = with(density) { navBottomPx.toDp().value }
                    val imeDp = with(density) { maxOf(0, imeBottomPx - navBottomPx).toDp().value }
                    bridge.emitInsets(topDp, navDp, imeDp, systemDark)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(bgFallback),
            ) {
                AndroidView(
                    modifier = Modifier
                        .fillMaxSize()
                        .semantics { contentDescription = webViewLabel },
                    factory = { ctx ->
                        createSaraWebView(
                            context = ctx,
                            bridge = bridge,
                            onPageFinished = {
                                pageLoaded = true
                                val topDp = with(density) { statusTopPx.toDp().value }
                                val navDp = with(density) { navBottomPx.toDp().value }
                                val imeDp = with(density) { maxOf(0, imeBottomPx - navBottomPx).toDp().value }
                                bridge.emitInsets(topDp, navDp, imeDp, systemDark)
                            },
                        ).also { webViewRef = it }
                    },
                )
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createSaraWebView(
        context: Context,
        bridge: SaraBridge,
        onPageFinished: () -> Unit,
    ): WebView {
        return WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(Color.TRANSPARENT)
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = WebView.OVER_SCROLL_NEVER

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = false
                allowFileAccess = false
                allowContentAccess = false
                javaScriptCanOpenWindowsAutomatically = false
                mediaPlaybackRequiresUserGesture = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                cacheMode = WebSettings.LOAD_NO_CACHE
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
                textZoom = 100
            }

            addJavascriptInterface(bridge, "SaraNative")

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse? {
                    val uri = request?.url ?: return null
                    if (uri.scheme != "https" || uri.host != LOCAL_HOST) {
                        return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), null)
                    }
                    val rawPath = uri.path.orEmpty().ifEmpty { "/index.html" }
                    val cleanPath = if (rawPath == "/") "index.html" else rawPath.trimStart('/')
                    if (cleanPath.contains("..") || cleanPath.contains("\\")) {
                        return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), null)
                    }
                    return runCatching {
                        val stream: InputStream = context.assets.open("www/$cleanPath")
                        WebResourceResponse(guessMimeType(cleanPath), "UTF-8", stream)
                    }.getOrElse {
                        WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), null)
                    }
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    val uri = request?.url ?: return true
                    if (uri.scheme == "https" && uri.host == LOCAL_HOST) {
                        return false
                    }
                    if (uri.scheme == "https") {
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW, uri))
                        }
                    }
                    return true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    onPageFinished()
                }
            }

            loadUrl("https://$LOCAL_HOST/index.html")
        }
    }

    private fun guessMimeType(path: String): String = when {
        path.endsWith(".html") -> "text/html"
        path.endsWith(".css") -> "text/css"
        path.endsWith(".js") -> "application/javascript"
        path.endsWith(".json") -> "application/json"
        path.endsWith(".svg") -> "image/svg+xml"
        path.endsWith(".png") -> "image/png"
        path.endsWith(".webp") -> "image/webp"
        path.endsWith(".woff2") -> "font/woff2"
        else -> "application/octet-stream"
    }

    private fun readImageAttachment(context: Context, uri: Uri): JSONObject? {
        return runCatching {
            val resolver = context.contentResolver
            val name = queryDisplayName(context, uri) ?: "photo.jpg"
            val rawBytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
            var sampleSize = 1
            while (maxOf(bounds.outWidth / sampleSize, bounds.outHeight / sampleSize) > 1280) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts) ?: return null
            val maxEdge = 1024
            val scaled = if (maxOf(bitmap.width, bitmap.height) > maxEdge) {
                val scale = maxEdge.toFloat() / maxOf(bitmap.width, bitmap.height)
                Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * scale).toInt().coerceAtLeast(1),
                    (bitmap.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                bitmap
            }
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
            val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()

            JSONObject().apply {
                put("kind", "image")
                put("name", name)
                put("mime", "image/jpeg")
                put("dataUrl", "data:image/jpeg;base64,$b64")
            }
        }.getOrNull()
    }

    private fun readTextAttachment(context: Context, uri: Uri): JSONObject? {
        return runCatching {
            val name = queryDisplayName(context, uri) ?: "file.txt"
            val content = context.contentResolver.openInputStream(uri)?.use { stream ->
                val buffer = ByteArray(MAX_TEXT_BYTES)
                val read = stream.read(buffer)
                if (read > 0) String(buffer, 0, read, Charsets.UTF_8) else ""
            } ?: return null
            if (content.isEmpty()) return null
            JSONObject().apply {
                put("kind", "text")
                put("name", name)
                put("content", content)
            }
        }.getOrNull()
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }

    companion object {
        private const val LOCAL_HOST = "sara.local"
        private const val MAX_TEXT_BYTES = 120 * 1024
    }
}
