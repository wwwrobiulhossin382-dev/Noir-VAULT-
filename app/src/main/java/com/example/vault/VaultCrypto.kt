package com.example.vault

import android.os.Build
import android.util.Base64
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.log2
import kotlin.math.roundToInt

object VaultCrypto {
  const val SALT_BYTES = 16
  const val IV_BYTES = 12
  private const val AES_KEY_BITS = 256
  private const val GCM_TAG_BITS = 128

  private const val UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
  private const val LOWER = "abcdefghijklmnopqrstuvwxyz"
  private const val NUMBERS = "0123456789"
  private const val SYMBOLS = "!@#\$%^&*()-_=+[]{};:,.?/"

  private val secureRandom = SecureRandom()

  fun randomBytes(length: Int): ByteArray {
    val bytes = ByteArray(length)
    secureRandom.nextBytes(bytes)
    return bytes
  }

  // Rejection sampling using SecureRandom 32-bit unsigned integers (zero modulo bias)
  fun randomInt(maxExclusive: Int): Int {
    require(maxExclusive > 0) { "Bound must be positive" }
    val range = 0x100000000L
    val limit = (range / maxExclusive.toLong()) * maxExclusive.toLong()
    val buf = ByteArray(4)
    while (true) {
      secureRandom.nextBytes(buf)
      val unsigned = ((buf[0].toLong() and 0xFFL) shl 24) or
        ((buf[1].toLong() and 0xFFL) shl 16) or
        ((buf[2].toLong() and 0xFFL) shl 8) or
        (buf[3].toLong() and 0xFFL)
      if (unsigned < limit) {
        return (unsigned % maxExclusive.toLong()).toInt()
      }
    }
  }

  fun toBase64(bytes: ByteArray): String =
    Base64.encodeToString(bytes, Base64.NO_WRAP)

  fun fromBase64(b64: String): ByteArray =
    Base64.decode(b64, Base64.DEFAULT)

  fun deriveAesKey(password: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
    val keyBytes: ByteArray = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val spec = PBEKeySpec(password, salt, iterations, AES_KEY_BITS)
      try {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        factory.generateSecret(spec).encoded
      } finally {
        spec.clearPassword()
      }
    } else {
      pbkdf2HmacSha256Fallback(password, salt, iterations)
    }
    return try {
      SecretKeySpec(keyBytes, "AES")
    } finally {
      Arrays.fill(keyBytes, 0.toByte())
    }
  }

  private fun pbkdf2HmacSha256Fallback(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
    val pwdBytes = String(password).toByteArray(Charsets.UTF_8)
    try {
      val mac = Mac.getInstance("HmacSHA256")
      mac.init(SecretKeySpec(pwdBytes, "HmacSHA256"))
      val input = ByteArray(salt.size + 4)
      System.arraycopy(salt, 0, input, 0, salt.size)
      input[salt.size] = 0
      input[salt.size + 1] = 0
      input[salt.size + 2] = 0
      input[salt.size + 3] = 1

      var u = mac.doFinal(input)
      val t = u.copyOf()
      for (i in 2..iterations) {
        u = mac.doFinal(u)
        for (j in t.indices) {
          t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
        }
      }
      return t
    } finally {
      Arrays.fill(pwdBytes, 0.toByte())
    }
  }

  fun encrypt(key: SecretKeySpec, plaintextJson: String): Pair<String, String> {
    val iv = randomBytes(IV_BYTES)
    val plainBytes = plaintextJson.toByteArray(Charsets.UTF_8)
    return try {
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
      val cipherBytes = cipher.doFinal(plainBytes)
      toBase64(iv) to toBase64(cipherBytes)
    } finally {
      Arrays.fill(plainBytes, 0.toByte())
    }
  }

  fun decrypt(key: SecretKeySpec, ivB64: String, ciphertextB64: String): String {
    val iv = fromBase64(ivB64)
    val cipherBytes = fromBase64(ciphertextB64)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
    val plainBytes = cipher.doFinal(cipherBytes)
    return try {
      String(plainBytes, Charsets.UTF_8)
    } finally {
      Arrays.fill(plainBytes, 0.toByte())
    }
  }

  fun validateEnvelopeJson(rawJson: String): EncryptedEnvelope {
    val obj = JSONObject(rawJson)
    val version = obj.optInt("version", -1)
    require(version >= 1) { "INVALID_VERSION" }

    val kdfObj = obj.optJSONObject("kdf") ?: throw IllegalArgumentException("INVALID_KDF")
    val kdfName = kdfObj.optString("name", "")
    val kdfHash = kdfObj.optString("hash", "")
    val iterations = kdfObj.optInt("iterations", -1)
    require(kdfName == KDF_NAME && kdfHash == KDF_HASH) { "UNSUPPORTED_KDF" }
    require(iterations >= 100_000) { "INVALID_ITERATIONS" }

    val salt = obj.optString("salt", "")
    val iv = obj.optString("iv", "")
    val ciphertext = obj.optString("ciphertext", "")
    require(salt.isNotEmpty() && iv.isNotEmpty() && ciphertext.isNotEmpty()) { "MISSING_CIPHER_FIELDS" }

    val saltBytes = fromBase64(salt)
    val ivBytes = fromBase64(iv)
    val cipherBytes = fromBase64(ciphertext)
    require(saltBytes.size == SALT_BYTES && ivBytes.size == IV_BYTES && cipherBytes.size >= 16) {
      "INVALID_FIELD_LENGTH"
    }

    return EncryptedEnvelope(
      version = version,
      kdf = KdfParams(kdfName, kdfHash, iterations),
      salt = salt,
      iv = iv,
      ciphertext = ciphertext
    )
  }

  fun generateSecurePassword(
    length: Int,
    upper: Boolean,
    lower: Boolean,
    numbers: Boolean,
    symbols: Boolean
  ): String {
    val clamped = length.coerceIn(8, 64)
    val pools = ArrayList<String>(4)
    if (upper) pools.add(UPPER)
    if (lower) pools.add(LOWER)
    if (numbers) pools.add(NUMBERS)
    if (symbols) pools.add(SYMBOLS)
    if (pools.isEmpty()) pools.add(LOWER)

    val combined = pools.joinToString("")
    val chars = CharArray(clamped)
    var idx = 0
    for (pool in pools) {
      if (idx < clamped) {
        chars[idx++] = pool[randomInt(pool.length)]
      }
    }
    while (idx < clamped) {
      chars[idx++] = combined[randomInt(combined.length)]
    }
    for (i in clamped - 1 downTo 1) {
      val j = randomInt(i + 1)
      val tmp = chars[i]
      chars[i] = chars[j]
      chars[j] = tmp
    }
    return String(chars)
  }

  fun evaluatePasswordStrength(password: String): PasswordStrength {
    if (password.isEmpty()) {
      return PasswordStrength(score = 0, label = "Empty", bits = 0, isWeak = false)
    }
    val hasLower = password.any { it in 'a'..'z' }
    val hasUpper = password.any { it in 'A'..'Z' }
    val hasDigit = password.any { it in '0'..'9' }
    val hasSymbol = password.any { !it.isLetterOrDigit() }
    val variety = listOf(hasLower, hasUpper, hasDigit, hasSymbol).count { it }

    var poolSize = 0
    if (hasLower) poolSize += 26
    if (hasUpper) poolSize += 26
    if (hasDigit) poolSize += 10
    if (hasSymbol) poolSize += 32
    val bits = if (poolSize > 0) (password.length * log2(poolSize.toDouble())).roundToInt() else 0

    var score = 0
    if (password.length >= 8) score++
    if (password.length >= 12) score++
    if (variety >= 3) score++
    if (password.length >= 16 && variety >= 3) score++

    val commonPattern = Regex("(password|123456|qwerty|letmein|admin|welcome|aaaaaa)", RegexOption.IGNORE_CASE)
    if (commonPattern.containsMatchIn(password) || password.toSet().size <= minOf(4, password.length / 2)) {
      score = minOf(score, 1)
    }
    val finalScore = maxOf(1, score)
    val labels = listOf("Very Weak", "Weak", "Fair", "Strong", "Very Strong")
    return PasswordStrength(
      score = finalScore,
      label = labels[finalScore],
      bits = bits,
      isWeak = password.length < 12 || finalScore < 3
    )
  }
}
