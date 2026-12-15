package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.provider.Settings
import android.util.Base64
import android.view.ViewGroup
import android.view.autofill.AutofillManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.example.autofill.VaultAutofillStore
import com.example.nativebridge.NoirWidgetProvider
import com.example.nativebridge.VaultGoogleAuthHelper
import com.example.nativebridge.VaultHardwareController
import com.example.nativebridge.VaultMediaVaultStore
import com.example.nativebridge.VaultSecurityBridge
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream

class MainActivity : ComponentActivity() {

  private var webView: WebView? = null
  private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
  private var pendingBridgeImportReqId: String? = null
  private var pendingMediaImportReqId: String? = null
  private var pendingPermReqId: String? = null
  private var pendingWidgetFavorites = false
  private var isLightThemeState by mutableStateOf(false)
  private var fallbackReloaded = false

  private lateinit var securityBridge: VaultSecurityBridge
  private lateinit var googleAuthHelper: VaultGoogleAuthHelper
  private lateinit var mediaVaultStore: VaultMediaVaultStore
  private lateinit var hardwareController: VaultHardwareController

  private val openBackupLauncher = registerForActivityResult(
    ActivityResultContracts.OpenDocument()
  ) { uri ->
    val bridgeReqId = pendingBridgeImportReqId
    pendingBridgeImportReqId = null
    if (bridgeReqId != null) {
      if (uri == null) {
        dispatchJsCallback("__vaultImportFileCallback", bridgeReqId, false, "", "CANCELLED")
      } else {
        try {
          val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
          if (raw != null) dispatchJsCallback("__vaultImportFileCallback", bridgeReqId, true, raw, "")
          else dispatchJsCallback("__vaultImportFileCallback", bridgeReqId, false, "", "EMPTY_FILE")
        } catch (_: Throwable) {
          dispatchJsCallback("__vaultImportFileCallback", bridgeReqId, false, "", "READ_FAILED")
        }
      }
      return@registerForActivityResult
    }

    val mediaReqId = pendingMediaImportReqId
    pendingMediaImportReqId = null
    if (mediaReqId != null) {
      handleMediaPickerResult(mediaReqId, uri)
      return@registerForActivityResult
    }

    val cb = pendingFileCallback
    pendingFileCallback = null
    cb?.onReceiveValue(if (uri != null) arrayOf(uri) else null)
  }

  private val pickVisualMediaLauncher = registerForActivityResult(
    ActivityResultContracts.PickVisualMedia()
  ) { uri ->
    val reqId = pendingMediaImportReqId
    pendingMediaImportReqId = null
    if (reqId != null) handleMediaPickerResult(reqId, uri)
  }

  private val requestPermissionLauncher = registerForActivityResult(
    ActivityResultContracts.RequestPermission()
  ) { granted ->
    val reqId = pendingPermReqId
    pendingPermReqId = null
    if (reqId != null) {
      dispatchJsCallback("__vaultPermissionCallback", reqId, granted, if (granted) "GRANTED" else "DENIED", "")
    }
  }

  private val backCallback = object : OnBackPressedCallback(true) {
    override fun handleOnBackPressed() {
      val view = webView
      if (view == null) {
        finish()
        return
      }
      view.evaluateJavascript("(window.__vaultHandleBack && window.__vaultHandleBack()) ? 'true' : 'false';") { result ->
        if (result != "\"true\"") {
          isEnabled = false
          finish()
        }
      }
    }
  }

  @SuppressLint("SetJavaScriptEnabled")
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    securityBridge = VaultSecurityBridge(this)
    googleAuthHelper = VaultGoogleAuthHelper(this, lifecycleScope)
    mediaVaultStore = VaultMediaVaultStore(this)
    hardwareController = VaultHardwareController(
      activity = this,
      mediaStore = mediaVaultStore,
      onNetworkChanged = { online, transport ->
        runOnUiThread {
          webView?.evaluateJavascript(
            "window.__vaultNetworkStateChanged && window.__vaultNetworkStateChanged($online, ${JSONObject.quote(transport)});",
            null
          )
        }
      },
      onPanicTriggered = { reason ->
        runOnUiThread {
          webView?.evaluateJavascript(
            "window.__vaultTriggerPanicLock && window.__vaultTriggerPanicLock(${JSONObject.quote(reason)});",
            null
          )
        }
      }
    )

    securityBridge.applyScreenshotProtection(securityBridge.isScreenshotProtectionEnabled())
    isLightThemeState = getSharedPreferences(UI_PREFS_NAME, Context.MODE_PRIVATE)
      .getBoolean(KEY_IS_LIGHT_THEME, false)
    pendingWidgetFavorites = intent?.getStringExtra("open_tab") == "favorites"
    applyNativeSystemBars(isLightThemeState)
    onBackPressedDispatcher.addCallback(this, backCallback)
    cleanupExportCache()
    configureServiceWorkerAssets()
    hardwareController.registerNetworkMonitor()

    setContent {
      val rootBg = if (isLightThemeState) Color(0xFFEEF4F0) else Color(0xFF03110C)
      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(rootBg)
          .windowInsetsPadding(WindowInsets.systemBars)
          .imePadding()
      ) {
        AndroidView(
          modifier = Modifier.fillMaxSize(),
          factory = { ctx -> createNoirWebView(ctx) }
        )
      }
    }
    googleAuthHelper.handleRedirectIntent(intent)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    googleAuthHelper.handleRedirectIntent(intent)
    val openTab = intent.getStringExtra("open_tab")
    if (openTab == "favorites") {
      pendingWidgetFavorites = true
      webView?.evaluateJavascript(
        "if (window.__vaultWidgetLaunchFavorites) { window.__vaultWidgetLaunchFavorites(); }",
        null
      )
    }
  }

  override fun onResume() {
    super.onResume()
    webView?.onResume()
    hardwareController.setForegroundState(true)
    hardwareController.pushCurrentNetworkState()
    googleAuthHelper.onActivityResumed()
  }

  override fun onPause() {
    hardwareController.setForegroundState(false)
    webView?.onPause()
    super.onPause()
  }

  override fun onStart() {
    super.onStart()
    webView?.evaluateJavascript("window.__vaultNativeForeground && window.__vaultNativeForeground();", null)
  }

  override fun onStop() {
    super.onStop()
    webView?.evaluateJavascript("window.__vaultNativeBackground && window.__vaultNativeBackground();", null)
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    val isNight = (newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val systemTheme = if (isNight) "dark" else "light"
    webView?.evaluateJavascript(
      "window.__vaultSystemThemeChanged && window.__vaultSystemThemeChanged(${JSONObject.quote(systemTheme)});",
      null
    )
  }

  override fun onDestroy() {
    hardwareController.unregisterNetworkMonitor()
    cancelPendingPickerRequests()
    pendingPermReqId = null
    webView?.apply {
      removeJavascriptInterface("AndroidBridge")
      destroy()
    }
    webView = null
    cleanupExportCache()
    super.onDestroy()
  }

  private fun applyNativeSystemBars(isLight: Boolean) {
    val barStyle = if (isLight) {
      SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
    } else {
      SystemBarStyle.dark(AndroidColor.TRANSPARENT)
    }
    enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
  }

  private fun cancelPendingPickerRequests() {
    val oldFileCb = pendingFileCallback
    pendingFileCallback = null
    oldFileCb?.onReceiveValue(null)

    val oldBridgeReqId = pendingBridgeImportReqId
    pendingBridgeImportReqId = null
    if (oldBridgeReqId != null) {
      dispatchJsCallback("__vaultImportFileCallback", oldBridgeReqId, false, "", "CANCELLED")
    }

    val oldMediaReqId = pendingMediaImportReqId
    pendingMediaImportReqId = null
    if (oldMediaReqId != null) {
      dispatchJsCallback("__vaultMediaPickCallback", oldMediaReqId, false, "", "CANCELLED")
    }
  }

  private fun handleMediaPickerResult(reqId: String, uri: Uri?) {
    if (uri == null) {
      dispatchJsCallback("__vaultMediaPickCallback", reqId, false, "", "CANCELLED")
      return
    }
    Thread {
      try {
        val meta = mediaVaultStore.importFromUri(uri)
        dispatchJsCallback("__vaultMediaPickCallback", reqId, true, meta.toString(), "")
      } catch (t: Throwable) {
        dispatchJsCallback("__vaultMediaPickCallback", reqId, false, "", t.message ?: "MEDIA_IMPORT_FAILED")
      }
    }.start()
  }

  private fun configureServiceWorkerAssets() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
      try {
        ServiceWorkerController.getInstance().setServiceWorkerClient(object : ServiceWorkerClient() {
          override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
            return interceptAppAsset(request.url)
          }
        })
      } catch (_: Throwable) {
      }
    }
  }

  @SuppressLint("SetJavaScriptEnabled")
  private fun createNoirWebView(context: Context): WebView {
    val wv = WebView(context).apply {
      setBackgroundColor(AndroidColor.parseColor(if (isLightThemeState) "#EEF4F0" else "#03110C"))
      layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
      )
      setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
      overScrollMode = WebView.OVER_SCROLL_IF_CONTENT_SCROLLS
      isVerticalScrollBarEnabled = false
      isHorizontalScrollBarEnabled = false
      isScrollbarFadingEnabled = true
      isHapticFeedbackEnabled = hardwareController.isHapticEnabled()

      settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = true
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        setSupportMultipleWindows(false)
        useWideViewPort = true
        loadWithOverviewMode = true
        builtInZoomControls = false
        displayZoomControls = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          safeBrowsingEnabled = false
        }
      }

      addJavascriptInterface(NoirAndroidBridge(), "AndroidBridge")

      webViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
          return interceptAppAsset(request?.url)
        }

        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
          val uri = request?.url ?: return true
          return !(uri.scheme == "https" && uri.host == APP_HOST)
        }

        override fun onPageFinished(view: WebView?, url: String?) {
          super.onPageFinished(view, url)
          if (pendingWidgetFavorites) {
            view?.evaluateJavascript(
              "if (window.__vaultWidgetLaunchFavorites) { window.__vaultWidgetLaunchFavorites(); }",
              null
            )
          }
        }

        override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
          if (request?.isForMainFrame == true && !fallbackReloaded && view != null) {
            fallbackReloaded = true
            try {
              val html = assets.open("index.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
              view.loadDataWithBaseURL("https://$APP_HOST/", html, "text/html", "utf-8", null)
            } catch (_: Throwable) {
            }
          }
        }

        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
          val parent = view?.parent as? ViewGroup
          try {
            view?.removeJavascriptInterface("AndroidBridge")
            parent?.removeView(view)
            view?.destroy()
          } catch (_: Throwable) {
          }
          webView = null
          if (parent != null && !isFinishing && !isDestroyed) {
            parent.post {
              if (!isFinishing && !isDestroyed) {
                parent.addView(createNoirWebView(parent.context))
              }
            }
          }
          return true
        }
      }

      webChromeClient = object : WebChromeClient() {
        override fun onShowFileChooser(
          webView: WebView?,
          filePathCallback: ValueCallback<Array<Uri>>?,
          fileChooserParams: FileChooserParams?
        ): Boolean {
          cancelPendingPickerRequests()
          pendingFileCallback = filePathCallback
          return try {
            openBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
            true
          } catch (_: Throwable) {
            pendingFileCallback?.onReceiveValue(null)
            pendingFileCallback = null
            false
          }
        }
      }

      loadUrl(APP_ENTRY_URL)
    }

    webView = wv
    return wv
  }

  private fun interceptAppAsset(uri: Uri?): WebResourceResponse? {
    if (uri == null || uri.scheme != "https" || uri.host != APP_HOST) return null
    val assetName = when (uri.path ?: "/") {
      "", "/", "/index.html" -> "index.html"
      "/sw.js" -> "sw.js"
      "/manifest.json" -> "manifest.json"
      else -> return WebResourceResponse(
        "text/plain",
        "utf-8",
        404,
        "Not Found",
        mapOf("Cache-Control" to "no-store"),
        ByteArrayInputStream(ByteArray(0))
      )
    }
    val mimeType = when (assetName) {
      "index.html" -> "text/html"
      "sw.js" -> "application/javascript"
      "manifest.json" -> "application/manifest+json"
      else -> "application/octet-stream"
    }
    return try {
      WebResourceResponse(
        mimeType,
        "utf-8",
        200,
        "OK",
        mapOf("Cache-Control" to "no-cache", "X-Content-Type-Options" to "nosniff"),
        assets.open(assetName)
      )
    } catch (_: Throwable) {
      null
    }
  }

  private fun cleanupExportCache() {
    try {
      File(cacheDir, "exports").listFiles()?.forEach { it.delete() }
    } catch (_: Throwable) {
    }
  }

  private fun dispatchJsCallback(fnName: String, reqId: String, ok: Boolean, payload: String, errMsg: String) {
    val script = "window.$fnName && window.$fnName(" +
      JSONObject.quote(reqId) + "," + ok + "," + JSONObject.quote(payload) + "," + JSONObject.quote(errMsg) + ");"
    runOnUiThread {
      webView?.evaluateJavascript(script, null)
    }
  }

  inner class NoirAndroidBridge {

    @JavascriptInterface
    fun copyToClipboard(secret: String?) {
      val value = secret ?: ""
      runOnUiThread {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return@runOnUiThread
        if (value.isEmpty()) {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) cm.clearPrimaryClip()
          else cm.setPrimaryClip(ClipData.newPlainText("", ""))
          return@runOnUiThread
        }
        val clip = ClipData.newPlainText("NOIR VAULT", value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
          clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }
        cm.setPrimaryClip(clip)
      }
    }

    @JavascriptInterface
    fun shareOrSaveFile(filename: String?, mimeType: String?, base64Data: String?, shareTitle: String?): Boolean {
      if (base64Data.isNullOrEmpty()) return false
      return try {
        cleanupExportCache()
        val exportDir = File(cacheDir, "exports").apply { mkdirs() }
        val safeName = (filename ?: "noir-vault-export.bin").replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val outFile = File(exportDir, safeName)
        if (outFile.exists()) outFile.delete()
        val bytes = Base64.decode(base64Data, Base64.DEFAULT)
        FileOutputStream(outFile, false).use { it.write(bytes) }
        bytes.fill(0)
        launchShareSheetForFile(outFile, mimeType, shareTitle)
        true
      } catch (_: Throwable) {
        false
      }
    }

    private fun launchShareSheetForFile(file: File, mimeType: String?, shareTitle: String?) {
      val uri = FileProvider.getUriForFile(this@MainActivity, "${BuildConfig.APPLICATION_ID}.fileprovider", file)
      val resolvedMime = if (!mimeType.isNullOrBlank()) mimeType else "application/octet-stream"
      val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = resolvedMime
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, file.name)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      val chooser = Intent.createChooser(sendIntent, shareTitle ?: "NOIR VAULT").apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      runOnUiThread { startActivity(chooser) }
    }

    @JavascriptInterface
    fun pickBackupFile(reqId: String) {
      runOnUiThread {
        cancelPendingPickerRequests()
        pendingBridgeImportReqId = reqId
        try {
          openBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        } catch (_: Throwable) {
          pendingBridgeImportReqId = null
          dispatchJsCallback("__vaultImportFileCallback", reqId, false, "", "PICKER_UNAVAILABLE")
        }
      }
    }

    @JavascriptInterface
    fun pickEncryptedMedia(reqId: String, mode: String) {
      runOnUiThread {
        cancelPendingPickerRequests()
        pendingMediaImportReqId = reqId
        try {
          when (mode) {
            "photo" -> pickVisualMediaLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            "video" -> pickVisualMediaLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
            "photo_video" -> pickVisualMediaLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            else -> openBackupLauncher.launch(arrayOf("*/*"))
          }
        } catch (_: Throwable) {
          pendingMediaImportReqId = null
          dispatchJsCallback("__vaultMediaPickCallback", reqId, false, "", "PICKER_UNAVAILABLE")
        }
      }
    }

    @JavascriptInterface
    fun readEncryptedMediaDataUrl(mediaId: String, mimeType: String): String {
      return try {
        val plain = mediaVaultStore.decryptBytes(mediaId)
        val out = "data:${mimeType.ifBlank { "application/octet-stream" }};base64," +
          Base64.encodeToString(plain, Base64.NO_WRAP)
        plain.fill(0)
        out
      } catch (_: Throwable) {
        ""
      }
    }

    @JavascriptInterface
    fun exportEncryptedMedia(mediaId: String, filename: String, mimeType: String): Boolean {
      return try {
        cleanupExportCache()
        val plain = mediaVaultStore.decryptBytes(mediaId)
        val exportDir = File(cacheDir, "exports").apply { mkdirs() }
        val safeName = filename.ifBlank { "vault_file.bin" }.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val outFile = File(exportDir, safeName)
        FileOutputStream(outFile, false).use { it.write(plain) }
        plain.fill(0)
        launchShareSheetForFile(outFile, mimeType, "Export Vault File")
        true
      } catch (_: Throwable) {
        false
      }
    }

    @JavascriptInterface
    fun deleteEncryptedMedia(mediaId: String): Boolean = mediaVaultStore.deleteMedia(mediaId)

    @JavascriptInterface
    fun purgeAllEncryptedMedia() {
      mediaVaultStore.purgeAllMedia()
    }

    @JavascriptInterface
    fun getMediaStorageStats(): String = mediaVaultStore.getStorageStats().toString()

    @JavascriptInterface
    fun getLegacyVaultEnvelope(): String? {
      return try {
        getSharedPreferences("local_vault_encrypted_store", Context.MODE_PRIVATE)
          .getString("encrypted_envelope_v1", null)
      } catch (_: Throwable) {
        null
      }
    }

    @JavascriptInterface
    fun canBiometric(): Boolean = securityBridge.canBiometric()

    @JavascriptInterface
    fun enrollBiometric(reqId: String, rawKeyB64: String) {
      securityBridge.enrollBiometric(rawKeyB64) { ok, payload, err ->
        dispatchJsCallback("__vaultBioCallback", reqId, ok, payload, err)
      }
    }

    @JavascriptInterface
    fun authenticateBiometric(reqId: String, needKey: Boolean) {
      securityBridge.authenticateBiometric(needKey, allowDeviceCred = true) { ok, payload, err ->
        dispatchJsCallback("__vaultBioCallback", reqId, ok, payload, err)
      }
    }

    @JavascriptInterface
    fun clearBiometric() = securityBridge.clearBiometric()

    @JavascriptInterface
    fun setScreenshotProtection(enabled: Boolean) = securityBridge.applyScreenshotProtection(enabled)

    @JavascriptInterface
    fun isScreenshotProtection(): Boolean = securityBridge.isScreenshotProtectionEnabled()

    @JavascriptInterface
    fun getAppDiagnostics(): String = securityBridge.getAppDiagnosticsJson()

    @JavascriptInterface
    fun signInWithGoogleCredentialManager(reqId: String, webClientId: String) {
      googleAuthHelper.signInWithCredentialManager(webClientId) { ok, payload, err ->
        dispatchJsCallback("__vaultGoogleSignInCallback", reqId, ok, payload, err)
      }
    }

    @JavascriptInterface
    fun startGoogleSystemBrowserOAuth(reqId: String, clientId: String, scopeStr: String, loginHint: String) {
      googleAuthHelper.startSystemBrowserPkceOAuth(reqId, clientId, scopeStr, loginHint) { ok, payload, err ->
        dispatchJsCallback("__vaultGoogleSignInCallback", reqId, ok, payload, err)
      }
    }

    @JavascriptInterface
    fun hasPermission(permType: String): Boolean {
      return when (permType) {
        "camera" -> ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        "notifications" -> Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
          ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        else -> false
      }
    }

    @JavascriptInterface
    fun requestPermission(reqId: String, permType: String) {
      runOnUiThread {
        val perm = when (permType) {
          "camera" -> Manifest.permission.CAMERA
          "notifications" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.POST_NOTIFICATIONS else ""
          else -> ""
        }
        if (perm.isEmpty()) {
          dispatchJsCallback("__vaultPermissionCallback", reqId, true, "GRANTED", "")
          return@runOnUiThread
        }
        if (ContextCompat.checkSelfPermission(this@MainActivity, perm) == PackageManager.PERMISSION_GRANTED) {
          dispatchJsCallback("__vaultPermissionCallback", reqId, true, "GRANTED", "")
          return@runOnUiThread
        }
        pendingPermReqId = reqId
        requestPermissionLauncher.launch(perm)
      }
    }

    @JavascriptInterface
    fun captureIntruderPhoto(reqId: String) {
      hardwareController.captureIntruderPhoto(this@MainActivity) { ok, payload, err ->
        dispatchJsCallback("__vaultIntruderCaptureCallback", reqId, ok, payload, err)
      }
    }

    @JavascriptInterface
    fun showSecurityNotification(title: String, body: String, notifId: Int) {
      hardwareController.showPrivacySafeNotification(title, body, notifId)
    }

    @JavascriptInterface
    fun configurePanicLock(enabled: Boolean, faceDown: Boolean, shakeSensitivity: String, unlocked: Boolean) {
      hardwareController.configurePanicLock(enabled, faceDown, shakeSensitivity, unlocked)
    }

    @JavascriptInterface
    fun switchLauncherIcon(style: String): Boolean = hardwareController.switchLauncherIcon(style)

    @JavascriptInterface
    fun getActiveLauncherIcon(): String = hardwareController.getActiveLauncherIcon()

    @JavascriptInterface
    fun performHaptic(kind: String?): Boolean {
      return hardwareController.performHaptic(webView, kind ?: "tap")
    }

    @JavascriptInterface
    fun setHapticEnabled(enabled: Boolean) {
      hardwareController.setHapticEnabled(enabled)
      runOnUiThread {
        webView?.isHapticFeedbackEnabled = enabled
      }
    }

    @JavascriptInterface
    fun isHapticEnabled(): Boolean = hardwareController.isHapticEnabled()

    @JavascriptInterface
    fun hasHapticSupport(): Boolean = hardwareController.hasHapticSupport()

    @JavascriptInterface
    fun setPreferredLanguage(lang: String?) {
      securityBridge.setPreferredLanguage(lang ?: "en")
    }

    @JavascriptInterface
    fun setSystemUiTheme(isLight: Boolean) {
      getSharedPreferences(UI_PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putBoolean(KEY_IS_LIGHT_THEME, isLight)
        .apply()
      runOnUiThread {
        isLightThemeState = isLight
        applyNativeSystemBars(isLight)
        webView?.setBackgroundColor(AndroidColor.parseColor(if (isLight) "#EEF4F0" else "#03110C"))
      }
    }

    @JavascriptInterface
    fun consumePendingWidgetLaunch(): String {
      return if (pendingWidgetFavorites) {
        pendingWidgetFavorites = false
        "favorites"
      } else {
        ""
      }
    }

    @JavascriptInterface
    fun updateWidgetFavorites(count: Int, titlesCsv: String) {
      NoirWidgetProvider.saveSummaryAndUpdate(this@MainActivity, count, titlesCsv)
    }

    @JavascriptInterface
    fun refreshNetworkState() = hardwareController.pushCurrentNetworkState()

    @JavascriptInterface
    fun isAutofillSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

    @JavascriptInterface
    fun isAutofillServiceEnabled(): Boolean {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
      return try {
        val afm = getSystemService(AutofillManager::class.java)
        afm?.hasEnabledAutofillServices() == true
      } catch (_: Throwable) {
        false
      }
    }

    @JavascriptInterface
    fun openSystemAutofillSettings(): Boolean {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
      return try {
        val intent = Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE).apply {
          data = Uri.parse("package:$packageName")
        }
        runOnUiThread { startActivity(intent) }
        true
      } catch (_: Throwable) {
        try {
          val fallback = Intent(Settings.ACTION_SETTINGS)
          runOnUiThread { startActivity(fallback) }
          true
        } catch (_: Throwable) {
          false
        }
      }
    }

    @JavascriptInterface
    fun openChromeAutofillSettings(): Boolean {
      return try {
        val intent = Intent(Intent.ACTION_APPLICATION_PREFERENCES).apply {
          addCategory(Intent.CATEGORY_DEFAULT)
          addCategory(Intent.CATEGORY_APP_BROWSER)
          addCategory(Intent.CATEGORY_PREFERENCE)
        }
        val chooser = Intent.createChooser(intent, "Browser Autofill Settings")
        runOnUiThread { startActivity(chooser) }
        true
      } catch (_: Throwable) {
        false
      }
    }

    @JavascriptInterface
    fun syncAutofillEntries(jsonPayload: String?): Boolean {
      if (jsonPayload.isNullOrBlank()) return false
      return VaultAutofillStore.syncEntries(this@MainActivity, jsonPayload)
    }

    @JavascriptInterface
    fun clearAutofillEntries() {
      VaultAutofillStore.clearAll(this@MainActivity)
    }

    @JavascriptInterface
    fun lockAutofillSession() {
      VaultAutofillStore.lockSession()
    }

    @JavascriptInterface
    fun setAutofillAuthRequired(required: Boolean) {
      VaultAutofillStore.setRequireAuthBeforeFill(this@MainActivity, required)
    }

    @JavascriptInterface
    fun getAutofillStatusJson(): String {
      val reqAuth = VaultAutofillStore.isRequireAuthBeforeFill(this@MainActivity)
      return JSONObject().apply {
        put("supported", isAutofillSupported())
        put("enabled", isAutofillServiceEnabled())
        put("entryCount", VaultAutofillStore.getEntryCount(this@MainActivity))
        put("pendingSaves", VaultAutofillStore.getPendingSaveCount(this@MainActivity))
        put("requireAuth", reqAuth)
        put("authRequired", reqAuth)
        put("unlocked", VaultAutofillStore.isSessionActive())
      }.toString()
    }

    @JavascriptInterface
    fun consumePendingAutofillSaves(): String {
      return VaultAutofillStore.consumePendingSavesJson(this@MainActivity)
    }
  }

  companion object {
    private const val APP_HOST = "appassets.androidplatform.net"
    private const val APP_ENTRY_URL = "https://$APP_HOST/index.html"
    private const val UI_PREFS_NAME = "noir_ui_native_prefs"
    private const val KEY_IS_LIGHT_THEME = "is_light_theme"
  }
}
