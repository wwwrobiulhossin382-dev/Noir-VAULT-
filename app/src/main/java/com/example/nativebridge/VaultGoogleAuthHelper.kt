package com.example.nativebridge

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.example.BuildConfig
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

class VaultGoogleAuthHelper(
  private val activity: Activity,
  private val scope: CoroutineScope
) {
  private val httpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(20, TimeUnit.SECONDS)
    .build()

  private var pendingPkceReqId: String? = null
  private var pendingPkceClientId: String? = null
  private var pendingPkceVerifier: String? = null
  private var pendingPkceState: String? = null
  private var pendingPkceCallback: ((Boolean, String, String) -> Unit)? = null
  private var resumeCancelJob: Job? = null

  fun signInWithCredentialManager(
    webClientId: String,
    onResult: (Boolean, String, String) -> Unit
  ) {
    val cleanId = webClientId.trim()
    if (cleanId.isEmpty() || !cleanId.endsWith(".apps.googleusercontent.com")) {
      onResult(false, "", "INVALID_CLIENT_ID_FORMAT")
      return
    }
    scope.launch(Dispatchers.Main) {
      try {
        val cm = CredentialManager.create(activity)
        val signInOption = GetSignInWithGoogleOption.Builder(cleanId)
          .setNonce(generateRandomUrlSafe(24))
          .build()
        val request = GetCredentialRequest.Builder()
          .addCredentialOption(signInOption)
          .build()

        val result = cm.getCredential(activity, request)
        val cred = result.credential
        if (cred is CustomCredential && cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
          val gid = GoogleIdTokenCredential.createFrom(cred.data)
          val payload = JSONObject().apply {
            put("email", gid.id)
            put("displayName", gid.displayName ?: gid.id)
            put("idToken", gid.idToken)
            put("pictureUrl", gid.profilePictureUri?.toString() ?: "")
            put("authMode", "credential_manager")
          }
          onResult(true, payload.toString(), "")
        } else {
          onResult(false, "", "UNEXPECTED_CREDENTIAL_TYPE")
        }
      } catch (_: GetCredentialCancellationException) {
        onResult(false, "", "OAUTH_CANCELLED")
      } catch (_: NoCredentialException) {
        onResult(false, "", "NO_GOOGLE_CREDENTIAL")
      } catch (e: GoogleIdTokenParsingException) {
        onResult(false, "", e.message ?: "TOKEN_PARSE_ERROR")
      } catch (e: GetCredentialException) {
        val msg = e.errorMessage?.toString() ?: e.message ?: "CREDENTIAL_ERROR"
        val mapped = if (msg.contains("invalid_client", true) || msg.contains("28444", true) || msg.contains("10:", true)) {
          "INVALID_CLIENT_CONFIG: $msg"
        } else {
          msg
        }
        onResult(false, "", mapped)
      } catch (t: Throwable) {
        onResult(false, "", t.message ?: "GOOGLE_SIGNIN_FAILED")
      }
    }
  }

  fun startSystemBrowserPkceOAuth(
    reqId: String,
    clientId: String,
    scopeStr: String,
    loginHint: String?,
    onResult: (Boolean, String, String) -> Unit
  ) {
    val cleanId = clientId.trim()
    if (cleanId.isEmpty()) {
      onResult(false, "", "MISSING_CLIENT_ID")
      return
    }
    val verifier = generateRandomUrlSafe(48)
    val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
    val challenge = Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    val state = generateRandomUrlSafe(16)
    val redirectUri = "${BuildConfig.APPLICATION_ID}:/oauth2redirect"

    resumeCancelJob?.cancel()
    resumeCancelJob = null
    pendingPkceReqId = reqId
    pendingPkceClientId = cleanId
    pendingPkceVerifier = verifier
    pendingPkceState = state
    pendingPkceCallback = onResult

    val authUri = Uri.Builder()
      .scheme("https")
      .authority("accounts.google.com")
      .path("/o/oauth2/v2/auth")
      .appendQueryParameter("client_id", cleanId)
      .appendQueryParameter("redirect_uri", redirectUri)
      .appendQueryParameter("response_type", "code")
      .appendQueryParameter("scope", scopeStr.ifBlank { "openid email profile https://www.googleapis.com/auth/drive.appdata" })
      .appendQueryParameter("code_challenge", challenge)
      .appendQueryParameter("code_challenge_method", "S256")
      .appendQueryParameter("state", state)
      .appendQueryParameter("prompt", "select_account consent")
      .apply {
        if (!loginHint.isNullOrBlank()) appendQueryParameter("login_hint", loginHint)
      }
      .build()

    activity.runOnUiThread {
      try {
        val intent = Intent(Intent.ACTION_VIEW, authUri).apply {
          addCategory(Intent.CATEGORY_BROWSABLE)
        }
        activity.startActivity(intent)
      } catch (_: Throwable) {
        clearPkcePending()
        onResult(false, "", "NO_SYSTEM_BROWSER")
      }
    }
  }

  fun handleRedirectIntent(intent: Intent?): Boolean {
    val uri = intent?.data ?: return false
    if (uri.scheme != BuildConfig.APPLICATION_ID || uri.path != "/oauth2redirect") return false

    val cb = pendingPkceCallback ?: return false
    val expectedState = pendingPkceState
    val verifier = pendingPkceVerifier
    val clientId = pendingPkceClientId
    clearPkcePending()

    val error = uri.getQueryParameter("error")
    if (!error.isNullOrBlank()) {
      val desc = uri.getQueryParameter("error_description") ?: error
      cb(false, "", if (error.contains("invalid_client", true)) "401_INVALID_CLIENT: $desc" else desc)
      return true
    }

    val state = uri.getQueryParameter("state")
    val code = uri.getQueryParameter("code")
    if (state.isNullOrBlank() || state != expectedState || code.isNullOrBlank() || verifier.isNullOrBlank() || clientId.isNullOrBlank()) {
      cb(false, "", "OAUTH_STATE_OR_CODE_INVALID")
      return true
    }

    val redirectUri = "${BuildConfig.APPLICATION_ID}:/oauth2redirect"
    scope.launch(Dispatchers.IO) {
      try {
        val form = FormBody.Builder()
          .add("client_id", clientId)
          .add("code", code)
          .add("code_verifier", verifier)
          .add("grant_type", "authorization_code")
          .add("redirect_uri", redirectUri)
          .build()
        val req = Request.Builder()
          .url("https://oauth2.googleapis.com/token")
          .post(form)
          .build()
        httpClient.newCall(req).execute().use { resp ->
          val rawBody = resp.body?.string().orEmpty()
          if (!resp.isSuccessful) {
            cb(false, "", "TOKEN_EXCHANGE_HTTP_${resp.code}: $rawBody")
            return@launch
          }
          val tokenObj = JSONObject(rawBody)
          val accessToken = tokenObj.optString("access_token", "")
          val expiresIn = tokenObj.optLong("expires_in", 3600L)
          val grantedScope = tokenObj.optString("scope", "")

          var email = ""
          var name = ""
          var picture = ""
          if (accessToken.isNotEmpty()) {
            try {
              val userReq = Request.Builder()
                .url("https://openidconnect.googleapis.com/v1/userinfo")
                .addHeader("Authorization", "Bearer $accessToken")
                .build()
              httpClient.newCall(userReq).execute().use { userResp ->
                if (userResp.isSuccessful) {
                  val uObj = JSONObject(userResp.body?.string().orEmpty())
                  email = uObj.optString("email", "")
                  name = uObj.optString("name", email)
                  picture = uObj.optString("picture", "")
                }
              }
            } catch (_: Throwable) {
            }
          }

          val out = JSONObject().apply {
            put("accessToken", accessToken)
            put("expiresIn", expiresIn)
            put("expiresAt", System.currentTimeMillis() + expiresIn * 1000L)
            put("scope", grantedScope)
            put("email", email)
            put("displayName", name.ifBlank { email })
            put("pictureUrl", picture)
            put("authMode", "system_browser_pkce")
          }
          cb(true, out.toString(), "")
        }
      } catch (t: Throwable) {
        cb(false, "", t.message ?: "TOKEN_EXCHANGE_FAILED")
      }
    }
    return true
  }

  fun onActivityResumed() {
    if (pendingPkceCallback == null) return
    resumeCancelJob?.cancel()
    resumeCancelJob = scope.launch(Dispatchers.Main) {
      delay(700L)
      val cb = pendingPkceCallback ?: return@launch
      clearPkcePending()
      cb(false, "", "OAUTH_CANCELLED")
    }
  }

  private fun clearPkcePending() {
    resumeCancelJob?.cancel()
    resumeCancelJob = null
    pendingPkceReqId = null
    pendingPkceClientId = null
    pendingPkceVerifier = null
    pendingPkceState = null
    pendingPkceCallback = null
  }

  private fun generateRandomUrlSafe(byteCount: Int): String {
    val bytes = ByteArray(byteCount)
    SecureRandom().nextBytes(bytes)
    return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
  }
}
