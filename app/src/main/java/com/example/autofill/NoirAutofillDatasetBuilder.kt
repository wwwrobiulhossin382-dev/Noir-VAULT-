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
    if (identity.isBlank() && password.isBlank()) return null

    val presentation = RemoteViews(context.packageName, R.layout.noir_autofill_dataset_item).apply {
      setTextViewText(R.id.autofill_title, entry.title)
      setTextViewText(R.id.autofill_subtitle, maskIdentity(identity.ifBlank { entry.domain.ifBlank { "Vault credential" } }))
      setTextViewText(R.id.autofill_badge, "NOIR")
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
    if (!hasValue) return null
    return builder.build()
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
