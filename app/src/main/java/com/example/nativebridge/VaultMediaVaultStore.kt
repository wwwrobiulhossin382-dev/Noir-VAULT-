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

  private fun getMediaDir(profileId: String = DEFAULT_PROFILE_ID): File =
    File(context.filesDir, mediaDirNameFor(profileId)).apply { mkdirs() }

  private fun getOrCreateMediaKey(profileId: String = DEFAULT_PROFILE_ID): SecretKey {
    val alias = mediaKeyAliasFor(profileId)
    val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
    if (ks.containsAlias(alias)) {
      val existing = ks.getKey(alias, null) as? SecretKey
      if (existing != null) return existing
    }
    val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
    val spec = KeyGenParameterSpec.Builder(
      alias,
      KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
    )
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setKeySize(256)
      .build()
    keyGen.init(spec)
    return keyGen.generateKey()
  }

  @JvmOverloads
  fun encryptAndStoreBytes(
    rawBytes: ByteArray,
    fileName: String,
    mimeType: String,
    profileId: String = DEFAULT_PROFILE_ID
  ): JSONObject {
    val safeProfile = VaultSecurityBridge.sanitizeProfileId(profileId)
    val mediaId = UUID.randomUUID().toString()
    val sha256 = MessageDigest.getInstance("SHA-256").digest(rawBytes).joinToString("") { "%02x".format(it) }
    val thumbB64 = buildSafeThumbnailBase64(rawBytes, mimeType, null)

    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMediaKey(safeProfile))
    val iv = cipher.iv
    val encrypted = cipher.doFinal(rawBytes)

    val outFile = File(getMediaDir(safeProfile), "$mediaId.nvenc")
    FileOutputStream(outFile, false).use { fos ->
      fos.write(byteArrayOf(iv.size.toByte()))
      fos.write(iv)
      fos.write(encrypted)
    }

    return JSONObject().apply {
      put("mediaId", mediaId)
      put("profileId", safeProfile)
      put("name", fileName.ifBlank { "vault_item_${System.currentTimeMillis()}" })
      put("mimeType", mimeType.ifBlank { "application/octet-stream" })
      put("size", rawBytes.size)
      put("sha256", sha256)
      put("thumbB64", thumbB64)
      put("createdAt", System.currentTimeMillis())
      put("durationMs", 0L)
    }
  }

  @JvmOverloads
  fun importFromUri(uri: Uri, profileId: String = DEFAULT_PROFILE_ID): JSONObject {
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
      val meta = encryptAndStoreBytes(rawBytes, displayName, mimeType, profileId)
      if (mimeType.startsWith("video/")) {
        if (meta.optString("thumbB64").isEmpty()) {
          meta.put("thumbB64", buildSafeThumbnailBase64(ByteArray(0), mimeType, uri))
        }
        meta.put("durationMs", extractVideoDurationMs(uri))
      }
      meta
    } finally {
      rawBytes.fill(0)
    }
  }

  @JvmOverloads
  fun decryptBytes(mediaId: String, profileId: String = DEFAULT_PROFILE_ID): ByteArray {
    val safeProfile = VaultSecurityBridge.sanitizeProfileId(profileId)
    val safeId = mediaId.replace(Regex("[^a-zA-Z0-9_-]"), "")
    val file = File(getMediaDir(safeProfile), "$safeId.nvenc")
    if (!file.exists()) throw IllegalStateException("MEDIA_NOT_FOUND")
    val packed = file.readBytes()
    if (packed.size < 14) throw IllegalStateException("CORRUPT_MEDIA")
    val ivLen = packed[0].toInt() and 0xFF
    val iv = packed.copyOfRange(1, 1 + ivLen)
    val payload = packed.copyOfRange(1 + ivLen, packed.size)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, getOrCreateMediaKey(safeProfile), GCMParameterSpec(128, iv))
    return cipher.doFinal(payload)
  }

  @JvmOverloads
  fun deleteMedia(mediaId: String, profileId: String = DEFAULT_PROFILE_ID): Boolean {
    val safeProfile = VaultSecurityBridge.sanitizeProfileId(profileId)
    val safeId = mediaId.replace(Regex("[^a-zA-Z0-9_-]"), "")
    val file = File(getMediaDir(safeProfile), "$safeId.nvenc")
    return if (file.exists()) file.delete() else false
  }

  @JvmOverloads
  fun purgeAllMedia(profileId: String = DEFAULT_PROFILE_ID) {
    val safeProfile = VaultSecurityBridge.sanitizeProfileId(profileId)
    val dir = getMediaDir(safeProfile)
    dir.listFiles()?.forEach { it.delete() }
    if (safeProfile != DEFAULT_PROFILE_ID) {
      dir.delete()
    }
  }

  @JvmOverloads
  fun getStorageStats(profileId: String = DEFAULT_PROFILE_ID): JSONObject {
    val safeProfile = VaultSecurityBridge.sanitizeProfileId(profileId)
    val files = getMediaDir(safeProfile).listFiles().orEmpty()
    val totalBytes = files.sumOf { it.length() }
    return JSONObject().apply {
      put("profileId", safeProfile)
      put("fileCount", files.size)
      put("count", files.size)
      put("totalBytes", totalBytes)
      put("freeDeviceBytes", getDeviceFreeSpaceBytes())
    }
  }

  fun getDeviceFreeSpaceBytes(): Long {
    return try {
      context.filesDir.usableSpace.coerceAtLeast(0L)
    } catch (_: Throwable) {
      0L
    }
  }

  private fun extractVideoDurationMs(uri: Uri): Long {
    val retriever = MediaMetadataRetriever()
    return try {
      retriever.setDataSource(context, uri)
      retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
    } catch (_: Throwable) {
      0L
    } finally {
      try {
        retriever.release()
      } catch (_: Throwable) {
      }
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
    private const val DEFAULT_PROFILE_ID = "default"
    private const val MEDIA_KEY_ALIAS = "noir_vault_media_aes_v1"
    private const val MEDIA_DIR_NAME = "encrypted_vault_media"
    private const val MAX_FILE_BYTES = 25 * 1024 * 1024

    fun mediaDirNameFor(profileId: String?): String {
      val safe = VaultSecurityBridge.sanitizeProfileId(profileId)
      return if (safe == DEFAULT_PROFILE_ID) MEDIA_DIR_NAME else "${MEDIA_DIR_NAME}_$safe"
    }

    fun mediaKeyAliasFor(profileId: String?): String {
      val safe = VaultSecurityBridge.sanitizeProfileId(profileId)
      return if (safe == DEFAULT_PROFILE_ID) MEDIA_KEY_ALIAS else "noir_vault_media_aes_$safe"
    }
  }
}
