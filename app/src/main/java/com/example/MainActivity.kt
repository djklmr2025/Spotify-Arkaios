package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

class MainActivity : Activity() {

    private lateinit var webView: WebView
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private lateinit var customViewContainer: FrameLayout
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    companion object {
        private const val FILE_CHOOSER_REQUEST_CODE = 1001
        private const val AUDIO_PERMISSION_REQUEST_CODE = 1002
        private const val NOTIFICATION_PERMISSION_REQUEST_CODE = 1003
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Manejador global de excepciones para depuración y evitar crash silencioso
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            android.util.Log.e("SpotifyArkaiosCrash", "CRASH FATAL en hilo ${thread.name}:", throwable)
            try {
                val crashFile = File(getExternalFilesDir(null), "crash.log")
                crashFile.writeText("Crash en ${System.currentTimeMillis()}:\n${throwable.stackTraceToString()}\n")
            } catch (_: Exception) {}
        }

        // Permitir orientación libre vertical y horizontal de forma segura
        try {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        } catch (e: Exception) {
            android.util.Log.w("SpotifyArkaios", "Aviso orientación: ${e.message}")
        }

        // Configurar barras del sistema oscuras y limpias (compatible vertical y horizontal)
        try {
            setupImmersiveMode()
        } catch (e: Exception) {
            android.util.Log.w("SpotifyArkaios", "Aviso barras de sistema: ${e.message}")
        }

        val rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#090D16"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        try {
            webView = WebView(this).apply {
                setBackgroundColor(Color.parseColor("#090D16"))
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
        } catch (e: Exception) {
            android.util.Log.e("SpotifyArkaios", "Error inicializando WebView: ${e.message}", e)
            return
        }

        customViewContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        rootLayout.addView(webView)
        rootLayout.addView(customViewContainer)
        setContentView(rootLayout)

        configureWebView()

        // Cargar el reproductor completo bajo origen HTTPS virtual para habilitar embeds de YouTube sin Error 153
        webView.loadUrl("https://spotify-arkaios.vercel.app/index.html")
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (customView != null) {
            hideCustomView()
        } else if (this::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun setupImmersiveMode() {
        try {
            window.statusBarColor = Color.parseColor("#090D16")
            window.navigationBarColor = Color.parseColor("#090D16")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.setDecorFitsSystemWindows(true)
                window.insetsController?.setSystemBarsAppearance(
                    0,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                )
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            }
        } catch (_: Exception) {}
    }

    private fun hasAudioReadPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    NOTIFICATION_PERMISSION_REQUEST_CODE
                )
            }
        }
    }

    private fun formatDurationMs(durationMs: Long): String {
        val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return String.format("%d:%02d", min, sec)
    }

    private fun queryAndDispatchDeviceMusic() {
        Thread {
            val array = JSONArray()
            try {
                val projection = arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.ALBUM,
                    MediaStore.Audio.Media.DURATION
                )
                val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
                val sortOrder = "${MediaStore.Audio.Media.DATE_ADDED} DESC"
                contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    null,
                    sortOrder
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                    val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                    val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                    val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                    var count = 0
                    while (cursor.moveToNext() && count < 500) {
                        val mediaId = cursor.getLong(idCol)
                        val title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() } ?: "Audio #$mediaId"
                        val artist = cursor.getString(artistCol)?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: "Biblioteca del Teléfono"
                        val album = cursor.getString(albumCol)?.takeIf { it.isNotBlank() } ?: "Almacenamiento Local"
                        val durMs = cursor.getLong(durCol)
                        val streamUrl = "https://spotify-arkaios.vercel.app/local-media/$mediaId"
                        val obj = JSONObject().apply {
                            put("id", "device_$mediaId")
                            put("mediaId", mediaId)
                            put("title", title)
                            put("artist", artist)
                            put("album", album)
                            put("duration", formatDurationMs(durMs))
                            put("durationMs", durMs)
                            put("url", streamUrl)
                            put("streamUrl", streamUrl)
                            put("cover", "cd_cover.svg")
                            put("genre", "Teléfono Local")
                            put("format", "LOCAL")
                            put("source", "DEVICE")
                        }
                        array.put(obj)
                        count++
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("SpotifyArkaiosMedia", "Error escaneando MediaStore: ${e.message}")
            }

            val payload = array.toString()
            runOnUiThread {
                if (this::webView.isInitialized) {
                    webView.evaluateJavascript(
                        "window.onNativeMusicScanned && window.onNativeMusicScanned($payload);",
                        null
                    )
                }
            }
        }.start()
    }

    inner class AndroidAudioBridge {
        @JavascriptInterface
        fun updatePlaybackState(title: String?, artist: String?, playing: Boolean) {
            runOnUiThread {
                if (playing) {
                    ensureNotificationPermissionIfNeeded()
                }
                val svcIntent = Intent(this@MainActivity, AudioPlaybackService::class.java).apply {
                    action = if (playing) AudioPlaybackService.ACTION_UPDATE else AudioPlaybackService.ACTION_STOP
                    putExtra(AudioPlaybackService.EXTRA_TITLE, title ?: "Spotify-Arkaios")
                    putExtra(AudioPlaybackService.EXTRA_ARTIST, artist ?: "Audio")
                    putExtra(AudioPlaybackService.EXTRA_PLAYING, playing)
                }
                try {
                    if (playing) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            startForegroundService(svcIntent)
                        } else {
                            startService(svcIntent)
                        }
                    } else {
                        startService(svcIntent)
                    }
                } catch (e: Exception) {
                    android.util.Log.w("SpotifyArkaiosAudio", "Error comunicando con AudioPlaybackService: ${e.message}")
                }
            }
        }

        @JavascriptInterface
        fun scanDeviceMusic() {
            runOnUiThread {
                if (hasAudioReadPermission()) {
                    queryAndDispatchDeviceMusic()
                } else {
                    val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        Manifest.permission.READ_MEDIA_AUDIO
                    } else {
                        Manifest.permission.READ_EXTERNAL_STORAGE
                    }
                    requestPermissions(arrayOf(perm), AUDIO_PERMISSION_REQUEST_CODE)
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        val settings: WebSettings = webView.settings

        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false

        // Permisos para cargar archivos y recursos locales
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.allowFileAccessFromFileURLs = true
        settings.allowUniversalAccessFromFileURLs = true

        // Viewport y escala horizontal
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.setSupportZoom(false)
        settings.builtInZoomControls = false
        settings.displayZoomControls = false

        // Cache y rendimiento
        settings.cacheMode = WebSettings.LOAD_DEFAULT

        // Ajustar User-Agent quitando marca 'wv' para evitar bloqueos del reproductor embebido de YouTube
        val defaultUa = settings.userAgentString ?: ""
        settings.userAgentString = defaultUa
            .replace("; wv)", ")")
            .replace("; wv", "")
            .replace("Version/4.0 ", "")

        // Habilitar cookies de terceros para el reproductor IFrame de YouTube
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            cookieManager.setAcceptThirdPartyCookies(webView, true)
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }

        // Registrar puente nativo para audio en segundo plano y escaneo de biblioteca del teléfono
        webView.addJavascriptInterface(AndroidAudioBridge(), "AndroidAudioBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val uri = request?.url ?: return null
                val host = uri.host?.lowercase() ?: ""
                val path = uri.path ?: "/"

                if (host == "spotify-arkaios.vercel.app") {
                    // Permitir que las llamadas al proxy serverless (/api/...) salgan a internet
                    if (path.startsWith("/api/")) {
                        return null
                    }

                    // Servir audio real del dispositivo vía MediaStore (/local-media/<id>)
                    if (path.startsWith("/local-media/")) {
                        val idStr = path.removePrefix("/local-media/").trim()
                        val mediaId = idStr.toLongOrNull()
                        return if (mediaId != null) {
                            try {
                                val contentUri = ContentUris.withAppendedId(
                                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                                    mediaId
                                )
                                val input = contentResolver.openInputStream(contentUri)
                                if (input != null) {
                                    val mime = contentResolver.getType(contentUri) ?: "audio/mpeg"
                                    WebResourceResponse(
                                        mime,
                                        null,
                                        200,
                                        "OK",
                                        mapOf(
                                            "Access-Control-Allow-Origin" to "*",
                                            "Accept-Ranges" to "bytes"
                                        ),
                                        input
                                    )
                                } else {
                                    WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", mapOf("Access-Control-Allow-Origin" to "*"), ByteArrayInputStream(ByteArray(0)))
                                }
                            } catch (e: Exception) {
                                WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", mapOf("Access-Control-Allow-Origin" to "*"), ByteArrayInputStream(ByteArray(0)))
                            }
                        } else {
                            WebResourceResponse("text/plain", "UTF-8", 400, "Bad Request", mapOf("Access-Control-Allow-Origin" to "*"), ByteArrayInputStream(ByteArray(0)))
                        }
                    }

                    // Servir pistas locales de /sdcard/ si existen en el dispositivo
                    if (path.startsWith("/local-sdcard/")) {
                        val relSdPath = path.removePrefix("/local-sdcard/")
                        val sdFile = File("/sdcard/$relSdPath")
                        return if (sdFile.exists() && sdFile.canRead()) {
                            WebResourceResponse(
                                getMimeType(relSdPath),
                                null,
                                200,
                                "OK",
                                mapOf("Access-Control-Allow-Origin" to "*"),
                                FileInputStream(sdFile)
                            )
                        } else {
                            WebResourceResponse(
                                "text/plain",
                                "UTF-8",
                                404,
                                "Not Found",
                                mapOf("Access-Control-Allow-Origin" to "*"),
                                ByteArrayInputStream(ByteArray(0))
                            )
                        }
                    }

                    val cleanPath = path.trimStart('/').ifEmpty { "index.html" }
                    val assetStream: InputStream? = try {
                        assets.open("web/$cleanPath")
                    } catch (e1: Exception) {
                        try {
                            assets.open(cleanPath)
                        } catch (e2: Exception) {
                            null
                        }
                    }

                    if (assetStream != null) {
                        val mimeType = getMimeType(cleanPath)
                        return WebResourceResponse(
                            mimeType,
                            "UTF-8",
                            200,
                            "OK",
                            mapOf(
                                "Access-Control-Allow-Origin" to "*",
                                "Cache-Control" to "no-cache"
                            ),
                            assetStream
                        )
                    }
                }

                return super.shouldInterceptRequest(view, request)
            }

            private fun getMimeType(filePath: String): String {
                val lower = filePath.lowercase()
                return when {
                    lower.endsWith(".html") -> "text/html"
                    lower.endsWith(".js") -> "application/javascript"
                    lower.endsWith(".css") -> "text/css"
                    lower.endsWith(".json") -> "application/json"
                    lower.endsWith(".svg") -> "image/svg+xml"
                    lower.endsWith(".png") -> "image/png"
                    lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
                    lower.endsWith(".webp") -> "image/webp"
                    lower.endsWith(".mp3") -> "audio/mpeg"
                    lower.endsWith(".flac") -> "audio/flac"
                    lower.endsWith(".m4a") -> "audio/mp4"
                    lower.endsWith(".woff2") -> "font/woff2"
                    else -> "application/octet-stream"
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                // No interceptar navegaciones internas dentro de iframes (ej. reproductor YouTube)
                if (request.isForMainFrame == false) {
                    return false
                }
                return handleUrl(url)
            }

            @Suppress("DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                if (url == null) return false
                return handleUrl(url)
            }

            private fun handleUrl(url: String): Boolean {
                // Mantener dentro del WebView: origen virtual local, assets locales y embeds de YouTube
                if (url.startsWith("https://spotify-arkaios.vercel.app") ||
                    url.startsWith("file:///") ||
                    url.contains("youtube.com/embed") ||
                    url.contains("youtube-nocookie.com/embed") ||
                    url.contains("localhost:8788")
                ) {
                    return false
                }

                // Abrir enlaces externos (como canal de YouTube o inaudio.org) en el navegador del sistema
                return try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    startActivity(intent)
                    true
                } catch (e: Exception) {
                    false
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback
                customViewContainer.addView(view)
                customViewContainer.visibility = View.VISIBLE
                webView.visibility = View.GONE
            }

            override fun onHideCustomView() {
                hideCustomView()
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback

                return try {
                    val acceptTypes = fileChooserParams?.acceptTypes ?: emptyArray()
                    val isM3u = acceptTypes.any { it.contains("m3u", ignoreCase = true) || it.contains("mpegurl", ignoreCase = true) }
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = if (isM3u) "*/*" else "audio/*"
                        if (!isM3u) {
                            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "application/octet-stream"))
                        }
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    }
                    startActivityForResult(Intent.createChooser(intent, "Seleccionar multimedia o playlist"), FILE_CHOOSER_REQUEST_CODE)
                    true
                } catch (e: Exception) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                android.util.Log.d("SpotifyArkaiosWeb", "[${consoleMessage?.messageLevel()}] ${consoleMessage?.message()} (line: ${consoleMessage?.lineNumber()})")
                return true
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == FILE_CHOOSER_REQUEST_CODE) {
            val callback = filePathCallback
            filePathCallback = null
            if (resultCode != RESULT_OK || data == null) {
                callback?.onReceiveValue(null)
                return
            }
            val results = mutableListOf<Uri>()
            val clipData = data.clipData
            if (clipData != null) {
                for (i in 0 until clipData.itemCount) {
                    clipData.getItemAt(i)?.uri?.let { results.add(it) }
                }
            } else {
                data.data?.let { results.add(it) }
            }
            callback?.onReceiveValue(if (results.isNotEmpty()) results.toTypedArray() else null)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == AUDIO_PERMISSION_REQUEST_CODE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                queryAndDispatchDeviceMusic()
            } else if (this::webView.isInitialized) {
                webView.evaluateJavascript(
                    "window.onNativeMusicPermissionDenied && window.onNativeMusicPermissionDenied();",
                    null
                )
            }
        }
    }

    private fun hideCustomView() {
        if (customView == null) return
        customViewContainer.visibility = View.GONE
        customViewContainer.removeView(customView)
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        webView.visibility = View.VISIBLE
        setupImmersiveMode()
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        setupImmersiveMode()
    }

    override fun onPause() {
        super.onPause()
        // NO llamar webView.onPause() para permitir que el audio siga reproduciéndose en segundo plano
    }

    override fun onDestroy() {
        try {
            val stopIntent = Intent(this, AudioPlaybackService::class.java).apply {
                action = AudioPlaybackService.ACTION_STOP
            }
            startService(stopIntent)
        } catch (_: Exception) {}
        if (this::webView.isInitialized) {
            webView.destroy()
        }
        super.onDestroy()
    }
}
