package com.example.nativebridge

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class VaultMediaVaultStore(private val context: Context) {

  private fun getMediaDir(): File = File(context.filesDir, MEDIA_DIR_NAME).apply { mkdirs() }

  private fun getOrCreateMediaKey(): SecretKey {
    val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
    if (ks.containsAlias(MEDIA_KEY_ALIAS)) {
      val existing = ks.getKey(MEDIA_KEY_ALIAS, null) as? SecretKey
      if (existing != null) return existing
    }
    val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
    val spec = KeyGenParameterSpec.Builder(
      MEDIA_KEY_ALIAS,
      KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
    )
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setKeySize(256)
      .build()
    keyGen.init(spec)
    return keyGen.generateKey()
  }

  fun encryptAndStoreBytes(rawBytes: ByteArray, fileName: String, mimeType: String): JSONObject {
    val mediaId = UUID.randomUUID().toString()
    val sha256 = MessageDigest.getInstance("SHA-256").digest(rawBytes).joinToString("") { "%02x".format(it) }
    val thumbB64 = buildSafeThumbnailBase64(rawBytes, mimeType, null)

    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMediaKey())
    val iv = cipher.iv
    val encrypted = cipher.doFinal(rawBytes)

    val outFile = File(getMediaDir(), "$mediaId.nvenc")
    FileOutputStream(outFile, false).use { fos ->
      fos.write(byteArrayOf(iv.size.toByte()))
      fos.write(iv)
      fos.write(encrypted)
    }

    return JSONObject().apply {
      put("mediaId", mediaId)
      put("name", fileName.ifBlank { "vault_item_${System.currentTimeMillis()}" })
      put("mimeType", mimeType.ifBlank { "application/octet-stream" })
      put("size", rawBytes.size)
      put("sha256", sha256)
      put("thumbB64", thumbB64)
      put("createdAt", System.currentTimeMillis())
    }
  }

  fun importFromUri(uri: Uri): JSONObject {
    val mimeType = context.contentResolver.getType(uri) ?: "application/octet-stream"
    var displayName = "file_${System.currentTimeMillis()}"
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
      if (cursor.moveToFirst()) {
        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (idx >= 0) {
          val candidate = cursor.getString(idx)
          if (!candidate.isNullOrBlank()) displayName = candidate
        }
      }
    }
    val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
      ?: throw IllegalStateException("EMPTY_INPUT_STREAM")
    if (rawBytes.size > MAX_FILE_BYTES) {
      rawBytes.fill(0)
      throw IllegalStateException("FILE_TOO_LARGE_MAX_25MB")
    }
    return try {
      val meta = encryptAndStoreBytes(rawBytes, displayName, mimeType)
      if (meta.optString("thumbB64").isEmpty() && mimeType.startsWith("video/")) {
        meta.put("thumbB64", buildSafeThumbnailBase64(ByteArray(0), mimeType, uri))
      }
      meta
    } finally {
      rawBytes.fill(0)
    }
  }

  fun decryptBytes(mediaId: String): ByteArray {
    val safeId = mediaId.replace(Regex("[^a-zA-Z0-9_-]"), "")
    val file = File(getMediaDir(), "$safeId.nvenc")
    if (!file.exists()) throw IllegalStateException("MEDIA_NOT_FOUND")
    val packed = file.readBytes()
    if (packed.size < 14) throw IllegalStateException("CORRUPT_MEDIA")
    val ivLen = packed[0].toInt() and 0xFF
    val iv = packed.copyOfRange(1, 1 + ivLen)
    val payload = packed.copyOfRange(1 + ivLen, packed.size)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, getOrCreateMediaKey(), GCMParameterSpec(128, iv))
    return cipher.doFinal(payload)
  }

  fun deleteMedia(mediaId: String): Boolean {
    val safeId = mediaId.replace(Regex("[^a-zA-Z0-9_-]"), "")
    val file = File(getMediaDir(), "$safeId.nvenc")
    return if (file.exists()) file.delete() else false
  }

  fun purgeAllMedia() {
    getMediaDir().listFiles()?.forEach { it.delete() }
  }

  fun getStorageStats(): JSONObject {
    val files = getMediaDir().listFiles().orEmpty()
    val totalBytes = files.sumOf { it.length() }
    return JSONObject().apply {
      put("fileCount", files.size)
      put("count", files.size)
      put("totalBytes", totalBytes)
    }
  }

  private fun buildSafeThumbnailBase64(rawBytes: ByteArray, mimeType: String, videoUri: Uri?): String {
    return try {
      var bmp: Bitmap? = null
      if (mimeType.startsWith("image/") && rawBytes.isNotEmpty()) {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
        var sample = 1
        while ((opts.outWidth / sample) > 260 || (opts.outHeight / sample) > 260) {
          sample *= 2
        }
        val decOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decOpts)
      } else if (mimeType.startsWith("video/") && videoUri != null) {
        val retriever = MediaMetadataRetriever()
        try {
          retriever.setDataSource(context, videoUri)
          bmp = retriever.frameAtTime
        } finally {
          retriever.release()
        }
      }
      if (bmp == null) return ""
      val scaled = scaleBitmapMax(bmp, 220)
      val baos = ByteArrayOutputStream()
      scaled.compress(Bitmap.CompressFormat.JPEG, 68, baos)
      if (scaled !== bmp) scaled.recycle()
      bmp.recycle()
      "data:image/jpeg;base64," + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    } catch (_: Throwable) {
      ""
    }
  }

  private fun scaleBitmapMax(src: Bitmap, maxDim: Int): Bitmap {
    val w = src.width
    val h = src.height
    if (w <= maxDim && h <= maxDim) return src
    val ratio = maxDim.toFloat() / maxOf(w, h).toFloat()
    val nw = (w * ratio).toInt().coerceAtLeast(1)
    val nh = (h * ratio).toInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(src, nw, nh, true)
  }

  companion object {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val MEDIA_KEY_ALIAS = "noir_vault_media_aes_v1"
    private const val MEDIA_DIR_NAME = "encrypted_vault_media"
    private const val MAX_FILE_BYTES = 25 * 1024 * 1024
  }
}
