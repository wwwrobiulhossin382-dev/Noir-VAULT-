package com.example.vault

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class VaultCategory(val label: String) {
  SOCIAL_MEDIA("Social Media"),
  BANK("Bank"),
  WIFI("WiFi"),
  EMAIL("Email"),
  OTHER("Other");

  companion object {
    fun fromLabel(label: String?): VaultCategory =
      entries.firstOrNull { it.label == label } ?: OTHER
  }
}

enum class WifiSecurity(val label: String) {
  WPA2("WPA2"),
  WPA3("WPA3"),
  OPEN("Open");

  companion object {
    fun fromLabel(label: String?): WifiSecurity =
      entries.firstOrNull { it.label == label } ?: WPA2
  }
}

enum class VaultSort(val label: String) {
  FAVORITES("Favorites first"),
  AZ("A–Z"),
  RECENT("Recently updated")
}

data class VaultEntry(
  val id: String = UUID.randomUUID().toString(),
  val title: String,
  val username: String = "",
  val password: String = "",
  val url: String = "",
  val notes: String = "",
  val category: VaultCategory = VaultCategory.SOCIAL_MEDIA,
  val favorite: Boolean = false,
  val ssid: String = "",
  val wifiSecurity: WifiSecurity = WifiSecurity.WPA2,
  val accountNumber: String = "",
  val pin: String = "",
  val cardLast4: String = "",
  val createdAt: Long = System.currentTimeMillis(),
  val updatedAt: Long = System.currentTimeMillis()
)

data class VaultData(
  val version: Int = CURRENT_SCHEMA_VERSION,
  val changesSinceBackup: Int = 0,
  val entries: List<VaultEntry> = emptyList()
)

data class KdfParams(
  val name: String = KDF_NAME,
  val hash: String = KDF_HASH,
  val iterations: Int = KDF_ITERATIONS
)

data class EncryptedEnvelope(
  val version: Int,
  val kdf: KdfParams,
  val salt: String,
  val iv: String,
  val ciphertext: String
)

data class PasswordStrength(
  val score: Int,
  val label: String,
  val bits: Int,
  val isWeak: Boolean
)

const val CURRENT_SCHEMA_VERSION = 1
const val KDF_NAME = "PBKDF2"
const val KDF_HASH = "SHA-256"
const val KDF_ITERATIONS = 600_000

object VaultSerializer {
  fun vaultDataToJson(data: VaultData): String {
    val root = JSONObject()
    root.put("version", CURRENT_SCHEMA_VERSION)
    root.put("changesSinceBackup", data.changesSinceBackup.coerceAtLeast(0))
    val arr = JSONArray()
    for (entry in data.entries) {
      val obj = JSONObject()
      obj.put("id", entry.id)
      obj.put("title", entry.title)
      obj.put("username", entry.username)
      obj.put("password", entry.password)
      obj.put("url", entry.url)
      obj.put("notes", entry.notes)
      obj.put("category", entry.category.label)
      obj.put("favorite", entry.favorite)
      obj.put("ssid", entry.ssid)
      obj.put("wifiSecurity", entry.wifiSecurity.label)
      obj.put("accountNumber", entry.accountNumber)
      obj.put("pin", entry.pin)
      obj.put("cardLast4", entry.cardLast4)
      obj.put("createdAt", entry.createdAt)
      obj.put("updatedAt", entry.updatedAt)
      arr.put(obj)
    }
    root.put("entries", arr)
    return root.toString()
  }

  fun migrate(rawJson: String, envelopeVersion: Int): VaultData {
    val root = JSONObject(rawJson)
    var schemaVer = if (root.has("version")) root.optInt("version", envelopeVersion) else envelopeVersion
    if (schemaVer < 1) schemaVer = 1
    // Future schema migrations can upgrade step-by-step here

    val now = System.currentTimeMillis()
    val rawArr = root.optJSONArray("entries") ?: JSONArray()
    val list = ArrayList<VaultEntry>(rawArr.length())
    for (i in 0 until rawArr.length()) {
      val obj = rawArr.optJSONObject(i) ?: continue
      list.add(
        VaultEntry(
          id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
          title = obj.optString("title", "Untitled"),
          username = obj.optString("username", ""),
          password = obj.optString("password", ""),
          url = obj.optString("url", ""),
          notes = obj.optString("notes", ""),
          category = VaultCategory.fromLabel(obj.optString("category", "Other")),
          favorite = obj.optBoolean("favorite", false),
          ssid = obj.optString("ssid", ""),
          wifiSecurity = WifiSecurity.fromLabel(obj.optString("wifiSecurity", "WPA2")),
          accountNumber = obj.optString("accountNumber", ""),
          pin = obj.optString("pin", ""),
          cardLast4 = obj.optString("cardLast4", ""),
          createdAt = obj.optLong("createdAt", now),
          updatedAt = obj.optLong("updatedAt", now)
        )
      )
    }
    val changes = root.optInt("changesSinceBackup", 0).coerceAtLeast(0)
    return VaultData(
      version = CURRENT_SCHEMA_VERSION,
      changesSinceBackup = changes,
      entries = list
    )
  }

  fun envelopeToJson(env: EncryptedEnvelope, pretty: Boolean = false): String {
    val kdfObj = JSONObject().apply {
      put("name", env.kdf.name)
      put("hash", env.kdf.hash)
      put("iterations", env.kdf.iterations)
    }
    val root = JSONObject().apply {
      put("version", env.version)
      put("kdf", kdfObj)
      put("salt", env.salt)
      put("iv", env.iv)
      put("ciphertext", env.ciphertext)
    }
    return if (pretty) root.toString(2) else root.toString()
  }
}
