package com.example.nativebridge

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.WindowManager
import com.example.BuildConfig
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class VaultSecurityBridge(private val activity: Activity) {

  fun isScreenshotProtectionEnabled(): Boolean {
    return activity.getSharedPreferences(NATIVE_PREFS, Context.MODE_PRIVATE)
      .getBoolean(KEY_SCREENSHOT_PROTECTION, false)
  }

  fun applyScreenshotProtection(enabled: Boolean) {
    activity.getSharedPreferences(NATIVE_PREFS, Context.MODE_PRIVATE)
      .edit()
      .putBoolean(KEY_SCREENSHOT_PROTECTION, enabled)
      .apply()
    activity.runOnUiThread {
      if (enabled) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
      } else {
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
      }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        activity.setRecentsScreenshotEnabled(!enabled)
      }
    }
  }

  fun setPreferredLanguage(lang: String) {
    val clean = if (lang == "bn") "bn" else "en"
    activity.getSharedPreferences(NATIVE_PREFS, Context.MODE_PRIVATE)
      .edit()
      .putString(KEY_APP_LANG, clean)
      .apply()
  }

  private fun isBangla(): Boolean {
    return activity.getSharedPreferences(NATIVE_PREFS, Context.MODE_PRIVATE)
      .getString(KEY_APP_LANG, "en") == "bn"
  }

  fun canBiometric(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
    return try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val bm = activity.getSystemService(BiometricManager::class.java)
        val authMask = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK
        bm?.canAuthenticate(authMask) == BiometricManager.BIOMETRIC_SUCCESS
      } else if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
        val bm = activity.getSystemService(BiometricManager::class.java)
        @Suppress("DEPRECATION")
        bm?.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
      } else {
        activity.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
      }
    } catch (_: Throwable) {
      false
    }
  }

  fun enrollBiometric(rawKeyB64: String, onResult: (Boolean, String, String) -> Unit) {
    enrollBiometric(DEFAULT_PROFILE_ID, rawKeyB64, onResult)
  }

  fun enrollBiometric(profileId: String, rawKeyB64: String, onResult: (Boolean, String, String) -> Unit) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
      onResult(false, "", "BIOMETRIC_UNSUPPORTED")
      return
    }
    val safeProfile = sanitizeProfileId(profileId)
    activity.runOnUiThread {
      val keyBytes = try {
        Base64.decode(rawKeyB64, Base64.DEFAULT)
      } catch (_: Throwable) {
        onResult(false, "", "INVALID_KEY")
        return@runOnUiThread
      }
      try {
        val secretKey = getOrCreateKeystoreSecretKey(safeProfile, recreate = true)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)

        val isBn = isBangla()
        val prompt = BiometricPrompt.Builder(activity)
          .setTitle(if (isBn) "বায়োমেট্রিক আনলক চালু করুন" else "Enable Biometric Unlock")
          .setSubtitle(
            if (isBn) "Android হার্ডওয়্যার কী-স্টোরে ভল্ট কী সুরক্ষিত করুন"
            else "Seal NOIR VAULT key in Android Hardware Keystore (Fingerprint / Face)"
          )
          .setNegativeButton(if (isBn) "বাতিল" else "Cancel", activity.mainExecutor) { _, _ ->
            keyBytes.fill(0)
            onResult(false, "", "BIOMETRIC_CANCELLED")
          }
          .build()

        prompt.authenticate(
          BiometricPrompt.CryptoObject(cipher),
          CancellationSignal(),
          activity.mainExecutor,
          object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
              try {
                val authedCipher = result?.cryptoObject?.cipher ?: throw IllegalStateException("Missing cipher")
                val sealed = authedCipher.doFinal(keyBytes)
                val iv = authedCipher.iv
                activity.getSharedPreferences(BIO_PREFS, Context.MODE_PRIVATE).edit()
                  .putString(bioIvKeyFor(safeProfile), Base64.encodeToString(iv, Base64.NO_WRAP))
                  .putString(bioDataKeyFor(safeProfile), Base64.encodeToString(sealed, Base64.NO_WRAP))
                  .apply()
                onResult(true, "", "")
              } catch (_: Throwable) {
                onResult(false, "", "BIOMETRIC_ENROLL_FAILED")
              } finally {
                keyBytes.fill(0)
              }
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
              keyBytes.fill(0)
              onResult(false, "", mapErrorCode(errorCode, errString))
            }
          }
        )
      } catch (_: Throwable) {
        keyBytes.fill(0)
        onResult(false, "", "BIOMETRIC_INIT_FAILED")
      }
    }
  }

  fun authenticateBiometric(needKey: Boolean, allowDeviceCred: Boolean, onResult: (Boolean, String, String) -> Unit) {
    authenticateBiometric(DEFAULT_PROFILE_ID, needKey, allowDeviceCred, null, onResult)
  }

  fun authenticateBiometric(
    profileId: String,
    needKey: Boolean,
    allowDeviceCred: Boolean,
    reasonOverride: String? = null,
    onResult: (Boolean, String, String) -> Unit
  ) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
      onResult(false, "", "BIOMETRIC_UNSUPPORTED")
      return
    }
    val safeProfile = sanitizeProfileId(profileId)
    activity.runOnUiThread {
      try {
        val prefs = activity.getSharedPreferences(BIO_PREFS, Context.MODE_PRIVATE)
        val ivB64 = prefs.getString(bioIvKeyFor(safeProfile), null)
        val dataB64 = prefs.getString(bioDataKeyFor(safeProfile), null)

        val isBn = isBangla()
        val subtitleText = if (!reasonOverride.isNullOrBlank()) {
          reasonOverride.take(120)
        } else {
          when {
            needKey && isBn -> "ফিঙ্গারপ্রিন্ট, ফেস বা ডিভাইস আনলক ব্যবহার করুন"
            needKey -> "Fingerprint, Face, or Device Unlock"
            isBn -> "সংবেদনশীল কার্যক্রম অনুমোদন করুন"
            else -> "Authorize sensitive vault action"
          }
        }
        val builder = BiometricPrompt.Builder(activity)
          .setTitle(
            when {
              needKey && isBn -> "NOIR VAULT আনলক করুন"
              needKey -> "Unlock NOIR VAULT"
              isBn -> "পরিচয় নিশ্চিত করুন"
              else -> "Confirm Identity"
            }
          )
          .setSubtitle(subtitleText)

        if (allowDeviceCred && !needKey && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          builder.setAllowedAuthenticators(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
              BiometricManager.Authenticators.BIOMETRIC_WEAK or
              BiometricManager.Authenticators.DEVICE_CREDENTIAL
          )
        } else {
          builder.setNegativeButton(
            if (isBn) "পাসওয়ার্ড ব্যবহার করুন" else "Use Password",
            activity.mainExecutor
          ) { _, _ ->
            onResult(false, "", "BIOMETRIC_CANCELLED")
          }
        }

        val prompt = builder.build()
        val signal = CancellationSignal()

        if (needKey) {
          if (ivB64 == null || dataB64 == null) {
            onResult(false, "", "BIOMETRIC_NOT_ENROLLED")
            return@runOnUiThread
          }
          val secretKey = getOrCreateKeystoreSecretKey(safeProfile, recreate = false)
          val cipher = Cipher.getInstance("AES/GCM/NoPadding")
          cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP)))

          prompt.authenticate(
            BiometricPrompt.CryptoObject(cipher),
            signal,
            activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
              override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                var plain: ByteArray? = null
                try {
                  val authedCipher = result?.cryptoObject?.cipher ?: throw IllegalStateException("Missing cipher")
                  plain = authedCipher.doFinal(Base64.decode(dataB64, Base64.NO_WRAP))
                  onResult(true, Base64.encodeToString(plain, Base64.NO_WRAP), "")
                } catch (_: Throwable) {
                  onResult(false, "", "BIOMETRIC_UNWRAP_FAILED")
                } finally {
                  plain?.fill(0)
                }
              }

              override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                onResult(false, "", mapErrorCode(errorCode, errString))
              }
            }
          )
        } else {
          prompt.authenticate(
            signal,
            activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
              override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                onResult(true, "", "")
              }

              override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                onResult(false, "", mapErrorCode(errorCode, errString))
              }
            }
          )
        }
      } catch (_: Throwable) {
        onResult(false, "", "BIOMETRIC_INIT_FAILED")
      }
    }
  }

  fun clearBiometric(profileId: String = DEFAULT_PROFILE_ID) {
    val safeProfile = sanitizeProfileId(profileId)
    try {
      activity.getSharedPreferences(BIO_PREFS, Context.MODE_PRIVATE).edit()
        .remove(bioIvKeyFor(safeProfile))
        .remove(bioDataKeyFor(safeProfile))
        .apply()
      val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
      val alias = bioAliasFor(safeProfile)
      if (ks.containsAlias(alias)) {
        ks.deleteEntry(alias)
      }
    } catch (_: Throwable) {
    }
  }

  fun getAppDiagnosticsJson(): String {
    val obj = JSONObject()
    obj.put("packageName", BuildConfig.APPLICATION_ID)
    obj.put("versionName", BuildConfig.VERSION_NAME)
    obj.put("androidSdk", Build.VERSION.SDK_INT)
    obj.put("androidRelease", Build.VERSION.RELEASE ?: "unknown")
    obj.put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
    obj.put("redirectScheme", "${BuildConfig.APPLICATION_ID}:/oauth2redirect")
    obj.put("screenshotProtection", isScreenshotProtectionEnabled())

    var sha1 = "unavailable"
    var sha256 = "unavailable"
    try {
      val pm = activity.packageManager
      val sigBytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val info = pm.getPackageInfo(activity.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val signers = info.signingInfo?.apkContentsSigners
        signers?.firstOrNull()?.toByteArray()
      } else {
        @Suppress("DEPRECATION")
        val info = pm.getPackageInfo(activity.packageName, PackageManager.GET_SIGNATURES)
        @Suppress("DEPRECATION")
        info.signatures?.firstOrNull()?.toByteArray()
      }
      if (sigBytes != null) {
        sha1 = formatFingerprint(MessageDigest.getInstance("SHA-1").digest(sigBytes))
        sha256 = formatFingerprint(MessageDigest.getInstance("SHA-256").digest(sigBytes))
      }
    } catch (_: Throwable) {
    }
    obj.put("sha1", sha1)
    obj.put("sha256", sha256)
    return obj.toString()
  }

  private fun formatFingerprint(bytes: ByteArray): String =
    bytes.joinToString(":") { "%02X".format(it) }

  private fun mapErrorCode(errorCode: Int, errString: CharSequence?): String {
    return when (errorCode) {
      BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED,
      BiometricPrompt.BIOMETRIC_ERROR_CANCELED,
      13 -> "BIOMETRIC_CANCELLED"
      BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT,
      BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT_PERMANENT -> "BIOMETRIC_LOCKOUT"
      else -> errString?.toString() ?: "BIOMETRIC_ERROR_$errorCode"
    }
  }

  private fun getOrCreateKeystoreSecretKey(profileId: String, recreate: Boolean): SecretKey {
    val alias = bioAliasFor(profileId)
    val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
    if (!recreate && ks.containsAlias(alias)) {
      val existing = ks.getKey(alias, null) as? SecretKey
      if (existing != null) return existing
    }
    if (ks.containsAlias(alias)) {
      ks.deleteEntry(alias)
    }
    val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
    val specBuilder = KeyGenParameterSpec.Builder(
      alias,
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

  companion object {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val DEFAULT_PROFILE_ID = "default"
    private const val BIO_KEY_ALIAS = "noir_vault_biometric_aes_key_v1"
    private const val BIO_PREFS = "noir_vault_bio_keystore"
    private const val BIO_IV_KEY = "bio_iv"
    private const val BIO_DATA_KEY = "bio_ciphertext"
    private const val NATIVE_PREFS = "noir_vault_native_prefs"
    private const val KEY_SCREENSHOT_PROTECTION = "screenshot_protection_on"
    private const val KEY_APP_LANG = "app_lang"

    fun sanitizeProfileId(profileId: String?): String {
      if (profileId.isNullOrBlank() || profileId == DEFAULT_PROFILE_ID) return DEFAULT_PROFILE_ID
      val clean = profileId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(32)
      return clean.ifBlank { DEFAULT_PROFILE_ID }
    }

    fun bioAliasFor(profileId: String?): String {
      val safe = sanitizeProfileId(profileId)
      return if (safe == DEFAULT_PROFILE_ID) BIO_KEY_ALIAS else "noir_vault_biometric_aes_key_$safe"
    }

    fun bioIvKeyFor(profileId: String?): String {
      val safe = sanitizeProfileId(profileId)
      return if (safe == DEFAULT_PROFILE_ID) BIO_IV_KEY else "bio_iv_$safe"
    }

    fun bioDataKeyFor(profileId: String?): String {
      val safe = sanitizeProfileId(profileId)
      return if (safe == DEFAULT_PROFILE_ID) BIO_DATA_KEY else "bio_ciphertext_$safe"
    }
  }
}
