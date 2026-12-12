package com.example

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Message
import android.os.PersistableBundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.ViewGroup
import android.webkit.JavascriptInterface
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class MainActivity : ComponentActivity() {

  private var webView: WebView? = null
  private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
  private var pendingBridgeImportReqId: String? = null
  private var oauthDialog: Dialog? = null
  private var fallbackReloaded = false

  private val openBackupLauncher = registerForActivityResult(
    ActivityResultContracts.OpenDocument()
  ) { uri ->
    val bridgeReqId = pendingBridgeImportReqId
    pendingBridgeImportReqId = null
    if (bridgeReqId != null) {
      if (uri == null) {
        dispatchImportFileResult(bridgeReqId, false, "", "CANCELLED")
      } else {
        try {
          val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
          if (raw != null) {
            dispatchImportFileResult(bridgeReqId, true, raw, "")
          } else {
            dispatchImportFileResult(bridgeReqId, false, "", "EMPTY_FILE")
          }
        } catch (_: Throwable) {
          dispatchImportFileResult(bridgeReqId, false, "", "READ_FAILED")
        }
      }
      return@registerForActivityResult
    }

    val cb = pendingFileCallback
    pendingFileCallback = null
    if (cb != null) {
      cb.onReceiveValue(if (uri != null) arrayOf(uri) else null)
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
        if (result == "\"true\"") {
          // Handled inside NOIR VAULT (keyboard, dirty guard, modal, or navigation)
        } else {
          isEnabled = false
          finish()
        }
      }
    }
  }

  @SuppressLint("SetJavaScriptEnabled")
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // Hide Recents task preview on Android 13+ without using FLAG_SECURE (which blacks out display capture / emulators)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      setRecentsScreenshotEnabled(false)
    }
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
    )
    onBackPressedDispatcher.addCallback(this, backCallback)
    cleanupExportCache()
    configureServiceWorkerAssets()

    setContent {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(Color(0xFF03110C))
          .windowInsetsPadding(WindowInsets.systemBars)
          .imePadding()
      ) {
        AndroidView(
          modifier = Modifier.fillMaxSize(),
          factory = { ctx -> createNoirWebView(ctx) }
        )
      }
    }
  }

  override fun onStart() {
    super.onStart()
    webView?.evaluateJavascript("window.__vaultNativeForeground && window.__vaultNativeForeground();", null)
  }

  override fun onStop() {
    super.onStop()
    webView?.evaluateJavascript("window.__vaultNativeBackground && window.__vaultNativeBackground();", null)
  }

  override fun onDestroy() {
    oauthDialog?.dismiss()
    oauthDialog = null
    pendingFileCallback?.onReceiveValue(null)
    pendingFileCallback = null
    pendingBridgeImportReqId = null
    webView?.apply {
      removeJavascriptInterface("AndroidBridge")
      destroy()
    }
    webView = null
    cleanupExportCache()
    super.onDestroy()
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
      setBackgroundColor(AndroidColor.parseColor("#03110C"))
      layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
      )
      overScrollMode = WebView.OVER_SCROLL_IF_CONTENT_SCROLLS
      isVerticalScrollBarEnabled = false
      isHorizontalScrollBarEnabled = false

      settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        databaseEnabled = true
        allowFileAccess = false
        allowContentAccess = true
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        setSupportMultipleWindows(true)
        javaScriptCanOpenWindowsAutomatically = true
        useWideViewPort = true
        loadWithOverviewMode = true
        builtInZoomControls = false
        displayZoomControls = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          safeBrowsingEnabled = true
        }
      }

      addJavascriptInterface(NoirAndroidBridge(), "AndroidBridge")

      webViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
          return interceptAppAsset(request?.url)
        }

        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
          val uri = request?.url ?: return true
          if (uri.scheme == "https" && uri.host == APP_HOST) {
            return false
          }
          return true
        }

        override fun onReceivedError(
          view: WebView?,
          request: WebResourceRequest?,
          error: WebResourceError?
        ) {
          if (request?.isForMainFrame == true && !fallbackReloaded && view != null) {
            fallbackReloaded = true
            try {
              val html = assets.open("index.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
              view.loadDataWithBaseURL("https://$APP_HOST/", html, "text/html", "utf-8", null)
            } catch (_: Throwable) {
            }
          }
        }
      }

      webChromeClient = object : WebChromeClient() {
        override fun onShowFileChooser(
          webView: WebView?,
          filePathCallback: ValueCallback<Array<Uri>>?,
          fileChooserParams: FileChooserParams?
        ): Boolean {
          pendingFileCallback?.onReceiveValue(null)
          pendingFileCallback = filePathCallback
          pendingBridgeImportReqId = null
          return try {
            openBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
            true
          } catch (_: Throwable) {
            pendingFileCallback?.onReceiveValue(null)
            pendingFileCallback = null
            false
          }
        }

        override fun onCreateWindow(
          view: WebView?,
          isDialog: Boolean,
          isUserGesture: Boolean,
          resultMsg: Message?
        ): Boolean {
          if (!isUserGesture || resultMsg == null) return false
          return openGoogleOAuthPopupWindow(resultMsg)
        }
      }

      loadUrl(APP_ENTRY_URL)
    }

    webView = wv
    return wv
  }

  @SuppressLint("SetJavaScriptEnabled")
  private fun openGoogleOAuthPopupWindow(resultMsg: Message): Boolean {
    val dialog = Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar)
    val popupWebView = WebView(this).apply {
      setBackgroundColor(AndroidColor.parseColor("#03110C"))
      settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
      }
      webViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
          return interceptAppAsset(request?.url)
        }

        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
          val uri = request?.url ?: return true
          val host = uri.host?.lowercase(Locale.US) ?: return true
          return !(uri.scheme == "https" && (host == APP_HOST || host == "accounts.google.com" || host.endsWith(".google.com")))
        }
      }
      webChromeClient = object : WebChromeClient() {
        override fun onCloseWindow(window: WebView?) {
          dialog.dismiss()
        }
      }
    }
    dialog.setContentView(popupWebView)
    dialog.setOnDismissListener {
      popupWebView.destroy()
      if (oauthDialog === dialog) oauthDialog = null
    }
    oauthDialog?.dismiss()
    oauthDialog = dialog
    dialog.show()

    val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
    transport.webView = popupWebView
    resultMsg.sendToTarget()
    return true
  }

  private fun interceptAppAsset(uri: Uri?): WebResourceResponse? {
    if (uri == null || uri.scheme != "https" || uri.host != APP_HOST) return null
    val rawPath = uri.path ?: "/"
    val assetName = when (rawPath) {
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
      val stream = assets.open(assetName)
      WebResourceResponse(
        mimeType,
        "utf-8",
        200,
        "OK",
        mapOf(
          "Cache-Control" to "no-cache",
          "X-Content-Type-Options" to "nosniff"
        ),
        stream
      )
    } catch (_: Throwable) {
      null
    }
  }

  private fun cleanupExportCache() {
    try {
      val dir = File(cacheDir, "exports")
      if (dir.exists()) {
        dir.listFiles()?.forEach { it.delete() }
      }
    } catch (_: Throwable) {
    }
  }

  private fun dispatchImportFileResult(reqId: String, ok: Boolean, rawText: String, errMsg: String) {
    val script = "window.__vaultImportFileCallback && window.__vaultImportFileCallback(" +
      JSONObject.quote(reqId) + "," + ok + "," + JSONObject.quote(rawText) + "," + JSONObject.quote(errMsg) + ");"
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
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            cm.clearPrimaryClip()
          } else {
            cm.setPrimaryClip(ClipData.newPlainText("", ""))
          }
          return@runOnUiThread
        }
        val clip = ClipData.newPlainText("NOIR VAULT", value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
          }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
          clip.description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
          }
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

        val uri = FileProvider.getUriForFile(
          this@MainActivity,
          "${BuildConfig.APPLICATION_ID}.fileprovider",
          outFile
        )
        val resolvedMime = if (!mimeType.isNullOrBlank()) mimeType else "application/octet-stream"
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
          type = resolvedMime
          putExtra(Intent.EXTRA_STREAM, uri)
          putExtra(Intent.EXTRA_SUBJECT, safeName)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, shareTitle ?: "NOIR VAULT").apply {
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runOnUiThread { startActivity(chooser) }
        true
      } catch (_: Throwable) {
        false
      }
    }

    @JavascriptInterface
    fun pickBackupFile(reqId: String) {
      runOnUiThread {
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = null
        pendingBridgeImportReqId = reqId
        try {
          openBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        } catch (_: Throwable) {
          pendingBridgeImportReqId = null
          dispatchImportFileResult(reqId, false, "", "PICKER_UNAVAILABLE")
        }
      }
    }

    @JavascriptInterface
    fun getLegacyVaultEnvelope(): String? {
      return try {
        val legacyPrefs = getSharedPreferences("local_vault_encrypted_store", Context.MODE_PRIVATE)
        legacyPrefs.getString("encrypted_envelope_v1", null)
      } catch (_: Throwable) {
        null
      }
    }

    @JavascriptInterface
    fun canBiometric(): Boolean {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
      return try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          val bm = getSystemService(BiometricManager::class.java)
          bm?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
        } else if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
          val bm = getSystemService(BiometricManager::class.java)
          @Suppress("DEPRECATION")
          bm?.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
        } else {
          packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
        }
      } catch (_: Throwable) {
        false
      }
    }

    @JavascriptInterface
    fun enrollBiometric(reqId: String, rawKeyB64: String) {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
        dispatchBioResult(reqId, false, "", "BIOMETRIC_UNSUPPORTED")
        return
      }
      runOnUiThread {
        try {
          val keyBytes = Base64.decode(rawKeyB64, Base64.DEFAULT)
          val secretKey = getOrCreateKeystoreSecretKey(recreate = true)
          val cipher = Cipher.getInstance("AES/GCM/NoPadding")
          cipher.init(Cipher.ENCRYPT_MODE, secretKey)

          val prompt = BiometricPrompt.Builder(this@MainActivity)
            .setTitle("Enable Biometric Unlock")
            .setSubtitle("Seal NOIR VAULT key in Android Hardware Keystore")
            .setNegativeButton("Cancel", mainExecutor) { _, _ ->
              keyBytes.fill(0)
              dispatchBioResult(reqId, false, "", "BIOMETRIC_CANCELLED")
            }
            .build()

          val signal = CancellationSignal()
          prompt.authenticate(
            BiometricPrompt.CryptoObject(cipher),
            signal,
            mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
              override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                try {
                  val authedCipher = result?.cryptoObject?.cipher ?: throw IllegalStateException("Missing cipher")
                  val sealed = authedCipher.doFinal(keyBytes)
                  val iv = authedCipher.iv
                  getSharedPreferences(BIO_PREFS, Context.MODE_PRIVATE).edit()
                    .putString(BIO_IV_KEY, Base64.encodeToString(iv, Base64.NO_WRAP))
                    .putString(BIO_DATA_KEY, Base64.encodeToString(sealed, Base64.NO_WRAP))
                    .apply()
                  dispatchBioResult(reqId, true, "", "")
                } catch (_: Throwable) {
                  dispatchBioResult(reqId, false, "", "BIOMETRIC_ENROLL_FAILED")
                } finally {
                  keyBytes.fill(0)
                }
              }

              override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                keyBytes.fill(0)
                dispatchBioResult(reqId, false, "", errString?.toString() ?: "BIOMETRIC_ERROR")
              }

              override fun onAuthenticationFailed() {
                // Keep prompt open for retry
              }
            }
          )
        } catch (_: Throwable) {
          dispatchBioResult(reqId, false, "", "BIOMETRIC_INIT_FAILED")
        }
      }
    }

    @JavascriptInterface
    fun authenticateBiometric(reqId: String, needKey: Boolean) {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
        dispatchBioResult(reqId, false, "", "BIOMETRIC_UNSUPPORTED")
        return
      }
      runOnUiThread {
        try {
          val prefs = getSharedPreferences(BIO_PREFS, Context.MODE_PRIVATE)
          val ivB64 = prefs.getString(BIO_IV_KEY, null)
          val dataB64 = prefs.getString(BIO_DATA_KEY, null)

          val prompt = BiometricPrompt.Builder(this@MainActivity)
            .setTitle(if (needKey) "Unlock NOIR VAULT" else "Confirm Identity")
            .setSubtitle(if (needKey) "Verify biometric to unlock your vault" else "Authorize sensitive action")
            .setNegativeButton("Use Password", mainExecutor) { _, _ ->
              dispatchBioResult(reqId, false, "", "BIOMETRIC_CANCELLED")
            }
            .build()

          val signal = CancellationSignal()

          if (needKey) {
            if (ivB64 == null || dataB64 == null) {
              dispatchBioResult(reqId, false, "", "BIOMETRIC_NOT_ENROLLED")
              return@runOnUiThread
            }
            val secretKey = getOrCreateKeystoreSecretKey(recreate = false)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP)))

            prompt.authenticate(
              BiometricPrompt.CryptoObject(cipher),
              signal,
              mainExecutor,
              object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                  var plain: ByteArray? = null
                  try {
                    val authedCipher = result?.cryptoObject?.cipher ?: throw IllegalStateException("Missing cipher")
                    plain = authedCipher.doFinal(Base64.decode(dataB64, Base64.NO_WRAP))
                    val outB64 = Base64.encodeToString(plain, Base64.NO_WRAP)
                    dispatchBioResult(reqId, true, outB64, "")
                  } catch (_: Throwable) {
                    dispatchBioResult(reqId, false, "", "BIOMETRIC_UNWRAP_FAILED")
                  } finally {
                    plain?.fill(0)
                  }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                  dispatchBioResult(reqId, false, "", errString?.toString() ?: "BIOMETRIC_ERROR")
                }
              }
            )
          } else {
            prompt.authenticate(
              signal,
              mainExecutor,
              object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                  dispatchBioResult(reqId, true, "", "")
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                  dispatchBioResult(reqId, false, "", errString?.toString() ?: "BIOMETRIC_ERROR")
                }
              }
            )
          }
        } catch (_: Throwable) {
          dispatchBioResult(reqId, false, "", "BIOMETRIC_INIT_FAILED")
        }
      }
    }

    @JavascriptInterface
    fun clearBiometric() {
      try {
        getSharedPreferences(BIO_PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (ks.containsAlias(BIO_KEY_ALIAS)) {
          ks.deleteEntry(BIO_KEY_ALIAS)
        }
      } catch (_: Throwable) {
      }
    }

    private fun getOrCreateKeystoreSecretKey(recreate: Boolean): SecretKey {
      val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
      if (!recreate && ks.containsAlias(BIO_KEY_ALIAS)) {
        val existing = ks.getKey(BIO_KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
      }
      if (ks.containsAlias(BIO_KEY_ALIAS)) {
        ks.deleteEntry(BIO_KEY_ALIAS)
      }
      val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
      val specBuilder = KeyGenParameterSpec.Builder(
        BIO_KEY_ALIAS,
        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
      )
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .setUserAuthenticationRequired(true)

      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        specBuilder.setInvalidatedByBiometricEnrollment(true)
      }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        specBuilder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
      }
      keyGen.init(specBuilder.build())
      return keyGen.generateKey()
    }

    private fun dispatchBioResult(reqId: String, ok: Boolean, keyB64: String, errMsg: String) {
      val script = "window.__vaultBioCallback && window.__vaultBioCallback(" +
        JSONObject.quote(reqId) + "," + ok + "," + JSONObject.quote(keyB64) + "," + JSONObject.quote(errMsg) + ");"
      runOnUiThread {
        webView?.evaluateJavascript(script, null)
      }
    }
  }

  companion object {
    private const val APP_HOST = "appassets.androidplatform.net"
    private const val APP_ENTRY_URL = "https://$APP_HOST/index.html"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val BIO_KEY_ALIAS = "noir_vault_biometric_aes_key_v1"
    private const val BIO_PREFS = "noir_vault_bio_keystore"
    private const val BIO_IV_KEY = "bio_iv"
    private const val BIO_DATA_KEY = "bio_ciphertext"
  }
}
