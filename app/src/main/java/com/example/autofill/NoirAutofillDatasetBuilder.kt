package com.example.autofill

import android.app.assist.AssistStructure
import android.content.Context
import android.os.Build
import android.service.autofill.Dataset
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import androidx.annotation.RequiresApi
import com.example.R

data class ParsedAutofillFields(
  val usernameIds: List<AutofillId>,
  val passwordIds: List<AutofillId>,
  val otpIds: List<AutofillId>,
  val webDomain: String?,
  val packageName: String?,
  val submittedUsername: String,
  val submittedPassword: String
) {
  val allIds: List<AutofillId>
    get() = (usernameIds + passwordIds + otpIds).distinct()
}

@RequiresApi(Build.VERSION_CODES.O)
object NoirAutofillDatasetBuilder {

  fun parseStructure(structure: AssistStructure): ParsedAutofillFields {
    val usernameIds = ArrayList<AutofillId>()
    val passwordIds = ArrayList<AutofillId>()
    val otpIds = ArrayList<AutofillId>()
    var detectedDomain: String? = null
    var capturedUsername = ""
    var capturedPassword = ""
    val pkg = structure.activityComponent?.packageName

    fun visit(node: AssistStructure.ViewNode) {
      if (detectedDomain.isNullOrBlank() && !node.webDomain.isNullOrBlank()) {
        detectedDomain = node.webDomain
      }
      val afId = node.autofillId
      val hints = node.autofillHints?.map { it.lowercase() }.orEmpty()
      val hintText = (node.hint ?: "").lowercase()
      val idEntry = (node.idEntry ?: "").lowercase()
      val htmlName = node.htmlInfo?.attributes?.joinToString(" ") { "${it.first}:${it.second}".lowercase() }.orEmpty()
      val combinedHints = (hints.joinToString(" ") + " " + hintText + " " + idEntry + " " + htmlName)

      val inputType = node.inputType
      val variation = inputType and InputType.TYPE_MASK_VARIATION
      val isPasswordInput = (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT && (
        variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
          variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
          variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        ) || (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER &&
        variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD

      val textVal = node.autofillValue?.let { if (it.isText) it.textValue.toString() else "" }
        ?: node.text?.toString().orEmpty()

      if (afId != null && (node.autofillType == View.AUTOFILL_TYPE_TEXT || node.className?.contains("EditText", true) == true || hints.isNotEmpty() || isPasswordInput)) {
        val isOtp = hints.any { it.contains("otp") } || combinedHints.contains("2fa") || combinedHints.contains("totp") || combinedHints.contains("verification code")
        val isPass = isPasswordInput || hints.any { it.contains("password") } || combinedHints.contains("password") || combinedHints.contains("passcode")
        val isUser = !isPass && !isOtp && (
          hints.any { it.contains("username") || it.contains("email") || it.contains("phone") } ||
            variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
            combinedHints.contains("user") ||
            combinedHints.contains("email") ||
            combinedHints.contains("login") ||
            combinedHints.contains("account") ||
            combinedHints.contains("phone") ||
            combinedHints.contains("identifier")
          )

        when {
          isOtp -> otpIds.add(afId)
          isPass -> {
            passwordIds.add(afId)
            if (textVal.isNotEmpty() && capturedPassword.isEmpty()) capturedPassword = textVal
          }
          isUser -> {
            usernameIds.add(afId)
            if (textVal.isNotEmpty() && capturedUsername.isEmpty()) capturedUsername = textVal
          }
        }
      }

      for (i in 0 until node.childCount) {
        visit(node.getChildAt(i))
      }
    }

    for (w in 0 until structure.windowNodeCount) {
      visit(structure.getWindowNodeAt(w).rootViewNode)
    }

    return ParsedAutofillFields(
      usernameIds = usernameIds.distinct(),
      passwordIds = passwordIds.distinct(),
      otpIds = otpIds.distinct(),
      webDomain = detectedDomain,
      packageName = pkg,
      submittedUsername = capturedUsername,
      submittedPassword = capturedPassword
    )
  }

  @Suppress("DEPRECATION")
  fun buildDataset(
    context: Context,
    entry: AutofillEntry,
    parsed: ParsedAutofillFields
  ): Dataset? {
    val identity = entry.username.ifBlank { entry.email }
    val password = entry.password
    val otpCode = if (parsed.otpIds.isNotEmpty() && entry.totpSecret.isNotBlank()) {
      generateTotpCode(entry.totpSecret)
    } else {
      ""
    }
    if (identity.isBlank() && password.isBlank() && otpCode.isBlank()) return null

    val badge = if (otpCode.isNotBlank() && parsed.passwordIds.isEmpty()) "OTP" else "NOIR"
    val presentation = RemoteViews(context.packageName, R.layout.noir_autofill_dataset_item).apply {
      setTextViewText(R.id.autofill_title, entry.title)
      setTextViewText(R.id.autofill_subtitle, maskIdentity(identity.ifBlank { entry.domain.ifBlank { "Vault credential" } }))
      setTextViewText(R.id.autofill_badge, badge)
    }

    val builder = Dataset.Builder(presentation)
    var hasValue = false

    if (identity.isNotBlank()) {
      parsed.usernameIds.forEach { id ->
        builder.setValue(id, AutofillValue.forText(identity))
        hasValue = true
      }
    }
    if (password.isNotBlank()) {
      parsed.passwordIds.forEach { id ->
        builder.setValue(id, AutofillValue.forText(password))
        hasValue = true
      }
    }
    if (otpCode.isNotBlank()) {
      parsed.otpIds.forEach { id ->
        builder.setValue(id, AutofillValue.forText(otpCode))
        hasValue = true
      }
    }
    if (!hasValue) return null
    return builder.build()
  }

  internal fun generateTotpCode(secretRaw: String, timeMillis: Long = System.currentTimeMillis()): String {
    val clean = secretRaw.uppercase().replace(Regex("[^A-Z2-7]"), "")
    if (clean.isEmpty()) return ""
    val keyBytes = decodeBase32(clean)
    if (keyBytes.isEmpty()) return ""
    return try {
      val counter = (timeMillis / 1000L) / 30L
      val msg = ByteArray(8)
      var v = counter
      for (i in 7 downTo 0) {
        msg[i] = (v and 0xffL).toByte()
        v = v ushr 8
      }
      val mac = javax.crypto.Mac.getInstance("HmacSHA1")
      mac.init(javax.crypto.spec.SecretKeySpec(keyBytes, "HmacSHA1"))
      val hash = mac.doFinal(msg)
      val offset = hash[hash.size - 1].toInt() and 0x0f
      val binary = ((hash[offset].toInt() and 0x7f) shl 24) or
        ((hash[offset + 1].toInt() and 0xff) shl 16) or
        ((hash[offset + 2].toInt() and 0xff) shl 8) or
        (hash[offset + 3].toInt() and 0xff)
      val otp = binary % 1_000_000
      otp.toString().padStart(6, '0')
    } catch (_: Throwable) {
      ""
    } finally {
      keyBytes.fill(0)
    }
  }

  private fun decodeBase32(clean: String): ByteArray {
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    val out = ArrayList<Byte>((clean.length * 5) / 8 + 1)
    var buffer = 0
    var bitsLeft = 0
    for (ch in clean) {
      val idx = alphabet.indexOf(ch)
      if (idx < 0) continue
      buffer = (buffer shl 5) or idx
      bitsLeft += 5
      if (bitsLeft >= 8) {
        out.add(((buffer shr (bitsLeft - 8)) and 0xff).toByte())
        bitsLeft -= 8
      }
    }
    return out.toByteArray()
  }

  fun buildPresentation(context: Context, title: String, subtitle: String, badge: String): RemoteViews {
    return RemoteViews(context.packageName, R.layout.noir_autofill_dataset_item).apply {
      setTextViewText(R.id.autofill_title, title)
      setTextViewText(R.id.autofill_subtitle, subtitle)
      setTextViewText(R.id.autofill_badge, badge)
    }
  }

  private fun maskIdentity(raw: String): String {
    if (raw.length <= 4) return raw
    val at = raw.indexOf('@')
    return if (at > 2) {
      raw.take(2) + "•••" + raw.substring(at)
    } else {
      raw
    }
  }
}
