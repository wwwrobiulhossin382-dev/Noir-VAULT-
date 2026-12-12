package com.example.vault

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class VaultStorage(context: Context) {
  private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  fun hasVault(): Boolean = prefs.contains(KEY_ENVELOPE)

  fun loadEnvelope(): EncryptedEnvelope? {
    val raw = prefs.getString(KEY_ENVELOPE, null) ?: return null
    return VaultCrypto.validateEnvelopeJson(raw)
  }

  fun saveEnvelope(envelope: EncryptedEnvelope): Boolean {
    val json = VaultSerializer.envelopeToJson(envelope, pretty = false)
    return prefs.edit().putString(KEY_ENVELOPE, json).commit()
  }

  fun wipe() {
    prefs.edit().remove(KEY_ENVELOPE).commit()
  }

  fun buildBackupFilename(): String {
    val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    return "vault-backup-${sdf.format(Date())}.json"
  }

  companion object {
    private const val PREFS_NAME = "local_vault_encrypted_store"
    private const val KEY_ENVELOPE = "encrypted_envelope_v1"
  }
}
