package com.example.autofill

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class AutofillEntry(
  val id: String,
  val title: String,
  val username: String,
  val email: String,
  val password: String,
  val url: String,
  val domain: String,
  val packageName: String,
  val totpSecret: String
)

object VaultAutofillStore {
  private const val PREFS_NAME = "noir_vault_autofill_store"
  private const val KEY_INDEX_IV = "af_index_iv"
  private const val KEY_INDEX_DATA = "af_index_data"
  private const val KEY_PENDING_IV = "af_pending_iv"
  private const val KEY_PENDING_DATA = "af_pending_data"
  private const val KEY_REQUIRE_AUTH = "af_require_auth"
  private const val KEY_ALIAS = "noir_vault_autofill_aes_v1"
  private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
  private const val SESSION_TTL_MS = 120_000L

  @Volatile
  private var sessionUnlockedUntilMs: Long = 0L

  fun markSessionUnlocked(ttlMs: Long = SESSION_TTL_MS) {
    sessionUnlockedUntilMs = System.currentTimeMillis() + ttlMs
  }

  fun lockSession() {
    sessionUnlockedUntilMs = 0L
  }

  fun isSessionActive(): Boolean {
    return System.currentTimeMillis() < sessionUnlockedUntilMs
  }

  fun setRequireAuthBeforeFill(context: Context, required: Boolean) {
    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .edit().putBoolean(KEY_REQUIRE_AUTH, required).apply()
  }

  fun isRequireAuthBeforeFill(context: Context): Boolean {
    return context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .getBoolean(KEY_REQUIRE_AUTH, true)
  }

  fun syncEntries(context: Context, jsonPayload: String): Boolean {
    return try {
      val arr = JSONArray(jsonPayload)
      val clean = JSONArray()
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val user = obj.optString("username", "").trim()
        val email = obj.optString("email", "").trim()
        val pass = obj.optString("password", "")
        if (user.isEmpty() && email.isEmpty() && pass.isEmpty()) continue
        val url = obj.optString("url", "").trim()
        val domain = obj.optString("domain", "").trim().ifEmpty { extractDomain(url) }
        val pkg = obj.optString("packageName", "").trim().ifEmpty { extractPackageFromUrl(url) }
        clean.put(JSONObject().apply {
          put("id", obj.optString("id", "af_$i"))
          put("title", obj.optString("title", "Vault Login").ifBlank { domain.ifBlank { "Vault Login" } })
          put("username", user)
          put("email", email)
          put("password", pass)
          put("url", url)
          put("domain", domain)
          put("packageName", pkg)
          put("totpSecret", obj.optString("totpSecret", "").trim())
        })
      }
      saveEncryptedJson(context, KEY_INDEX_IV, KEY_INDEX_DATA, clean.toString())
      markSessionUnlocked()
      true
    } catch (_: Throwable) {
      false
    }
  }

  fun clearAll(context: Context) {
    lockSession()
    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .edit()
      .remove(KEY_INDEX_IV)
      .remove(KEY_INDEX_DATA)
      .remove(KEY_PENDING_IV)
      .remove(KEY_PENDING_DATA)
      .apply()
  }

  fun loadEntries(context: Context): List<AutofillEntry> {
    val raw = loadDecryptedJson(context, KEY_INDEX_IV, KEY_INDEX_DATA) ?: return emptyList()
    return try {
      val arr = JSONArray(raw)
      val list = ArrayList<AutofillEntry>(arr.length())
      for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        list.add(
          AutofillEntry(
            id = o.optString("id", ""),
            title = o.optString("title", "Vault Login"),
            username = o.optString("username", ""),
            email = o.optString("email", ""),
            password = o.optString("password", ""),
            url = o.optString("url", ""),
            domain = o.optString("domain", ""),
            packageName = o.optString("packageName", ""),
            totpSecret = o.optString("totpSecret", "")
          )
        )
      }
      list
    } catch (_: Throwable) {
      emptyList()
    }
  }

  fun findMatches(context: Context, webDomain: String?, packageName: String?): Pair<List<AutofillEntry>, List<AutofillEntry>> {
    val all = loadEntries(context)
    val cleanDomain = normalizeHost(webDomain)
    val cleanPkg = packageName?.trim()?.lowercase().orEmpty()

    if (cleanDomain.isEmpty() && cleanPkg.isEmpty()) {
      return Pair(all.take(16), all)
    }

    val matched = all.filter { entry ->
      val eDomain = normalizeHost(entry.domain.ifEmpty { extractDomain(entry.url) })
      val ePkg = entry.packageName.trim().lowercase()
      val eTitle = entry.title.trim().lowercase()

      val domainHit = cleanDomain.isNotEmpty() && eDomain.isNotEmpty() && (
        eDomain == cleanDomain ||
          cleanDomain.endsWith(".$eDomain") ||
          eDomain.endsWith(".$cleanDomain")
        )
      val pkgHit = cleanPkg.isNotEmpty() && ePkg.isNotEmpty() && ePkg == cleanPkg
      val heuristicPkgHit = cleanPkg.isNotEmpty() && eTitle.isNotEmpty() &&
        cleanPkg.split('.').any { part -> part.length >= 4 && eTitle.contains(part) }
      val heuristicDomainHit = cleanDomain.isNotEmpty() && eTitle.isNotEmpty() &&
        cleanDomain.split('.').firstOrNull { it.length >= 4 }?.let { eTitle.contains(it) } == true

      domainHit || pkgHit || heuristicPkgHit || heuristicDomainHit
    }

    return Pair(matched.take(16), all)
  }

  fun queuePendingSave(
    context: Context,
    title: String,
    username: String,
    password: String,
    webDomain: String?,
    packageName: String?
  ): Boolean {
    if (password.isEmpty() && username.isEmpty()) return false
    return try {
      val existingRaw = loadDecryptedJson(context, KEY_PENDING_IV, KEY_PENDING_DATA)
      val arr = if (!existingRaw.isNullOrBlank()) JSONArray(existingRaw) else JSONArray()
      val domain = normalizeHost(webDomain)
      val url = if (domain.isNotEmpty()) "https://$domain" else if (!packageName.isNullOrBlank()) "app://$packageName" else ""
      val obj = JSONObject().apply {
        put("title", title.ifBlank { domain.ifBlank { packageName ?: "Saved Login" } })
        put("username", username)
        put("password", password)
        put("url", url)
        put("domain", domain)
        put("packageName", packageName.orEmpty())
        put("savedAt", System.currentTimeMillis())
      }
      arr.put(obj)
      saveEncryptedJson(context, KEY_PENDING_IV, KEY_PENDING_DATA, arr.toString())

      // Also append immediately to active index so subsequent fills work without delay
      val currentRaw = loadDecryptedJson(context, KEY_INDEX_IV, KEY_INDEX_DATA)
      val idxArr = if (!currentRaw.isNullOrBlank()) JSONArray(currentRaw) else JSONArray()
      obj.put("id", "af_pending_${System.currentTimeMillis()}")
      idxArr.put(obj)
      saveEncryptedJson(context, KEY_INDEX_IV, KEY_INDEX_DATA, idxArr.toString())
      true
    } catch (_: Throwable) {
      false
    }
  }

  fun consumePendingSavesJson(context: Context): String {
    val raw = loadDecryptedJson(context, KEY_PENDING_IV, KEY_PENDING_DATA) ?: return "[]"
    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .edit().remove(KEY_PENDING_IV).remove(KEY_PENDING_DATA).apply()
    return raw
  }

  fun getPendingSaveCount(context: Context): Int {
    val raw = loadDecryptedJson(context, KEY_PENDING_IV, KEY_PENDING_DATA) ?: return 0
    return try { JSONArray(raw).length() } catch (_: Throwable) { 0 }
  }

  fun getEntryCount(context: Context): Int = loadEntries(context).size

  private fun saveEncryptedJson(context: Context, ivKey: String, dataKey: String, json: String) {
    val key = getOrCreateKey()
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, key)
    val bytes = json.toByteArray(Charsets.UTF_8)
    val sealed = cipher.doFinal(bytes)
    bytes.fill(0)
    val iv = cipher.iv
    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .edit()
      .putString(ivKey, Base64.encodeToString(iv, Base64.NO_WRAP))
      .putString(dataKey, Base64.encodeToString(sealed, Base64.NO_WRAP))
      .apply()
  }

  private fun loadDecryptedJson(context: Context, ivKey: String, dataKey: String): String? {
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val ivB64 = prefs.getString(ivKey, null) ?: return null
    val dataB64 = prefs.getString(dataKey, null) ?: return null
    return try {
      val key = getOrCreateKey()
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP)))
      val plain = cipher.doFinal(Base64.decode(dataB64, Base64.NO_WRAP))
      val str = String(plain, Charsets.UTF_8)
      plain.fill(0)
      str
    } catch (_: Throwable) {
      null
    }
  }

  private fun getOrCreateKey(): SecretKey {
    val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
    if (ks.containsAlias(KEY_ALIAS)) {
      val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
      if (existing != null) return existing
    }
    val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
    val spec = KeyGenParameterSpec.Builder(
      KEY_ALIAS,
      KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
    )
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setKeySize(256)
      .build()
    gen.init(spec)
    return gen.generateKey()
  }

  private fun extractDomain(url: String): String {
    val clean = url.trim()
    if (clean.isEmpty() || clean.startsWith("app://", ignoreCase = true)) return ""
    return try {
      val normalized = if (clean.contains("://")) clean else "https://$clean"
      normalizeHost(URI(normalized).host)
    } catch (_: Throwable) {
      normalizeHost(clean)
    }
  }

  private fun extractPackageFromUrl(url: String): String {
    val clean = url.trim()
    return if (clean.startsWith("app://", ignoreCase = true)) clean.substring(6).trim() else ""
  }

  fun normalizeHost(host: String?): String {
    return (host ?: "")
      .trim()
      .lowercase()
      .removePrefix("www.")
      .substringBefore(':')
      .substringBefore('/')
  }
}
