package com.example.autofill

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.SaveCallback
import android.service.autofill.SaveInfo
import android.service.autofill.SaveRequest
import androidx.annotation.RequiresApi

@RequiresApi(Build.VERSION_CODES.O)
class NoirAutofillService : AutofillService() {

  override fun onFillRequest(
    request: FillRequest,
    cancellationSignal: CancellationSignal,
    callback: FillCallback
  ) {
    if (cancellationSignal.isCanceled) return
    val structure = request.fillContexts.lastOrNull()?.structure
    if (structure == null) {
      callback.onSuccess(null)
      return
    }

    val parsed = NoirAutofillDatasetBuilder.parseStructure(structure)
    if (parsed.allIds.isEmpty()) {
      callback.onSuccess(null)
      return
    }

    val responseBuilder = FillResponse.Builder()
    attachSaveInfo(responseBuilder, parsed)

    val entries = VaultAutofillStore.loadEntries(this)
    val requireAuth = VaultAutofillStore.isRequireAuthBeforeFill(this)
    val sessionActive = VaultAutofillStore.isSessionActive()

    if (entries.isEmpty()) {
      callback.onSuccess(responseBuilder.build())
      return
    }

    if (requireAuth && !sessionActive) {
      val authIntent = Intent(this, NoirAutofillAuthActivity::class.java).apply {
        putExtra(NoirAutofillAuthActivity.EXTRA_DOMAIN, parsed.webDomain.orEmpty())
        putExtra(NoirAutofillAuthActivity.EXTRA_PACKAGE, parsed.packageName.orEmpty())
        putExtra(NoirAutofillAuthActivity.EXTRA_PICKER_MODE, false)
      }
      val pi = PendingIntent.getActivity(
        this,
        request.id,
        authIntent,
        PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_MUTABLE
      )
      val presentation = NoirAutofillDatasetBuilder.buildPresentation(
        this,
        "Unlock NOIR VAULT Autofill",
        parsed.webDomain?.takeIf { it.isNotBlank() } ?: (parsed.packageName ?: "Verify to fill credentials"),
        "LOCKED"
      )
      @Suppress("DEPRECATION")
      responseBuilder.setAuthentication(parsed.allIds.toTypedArray(), pi.intentSender, presentation)
      callback.onSuccess(responseBuilder.build())
      return
    }

    val (matched, all) = VaultAutofillStore.findMatches(this, parsed.webDomain, parsed.packageName)
    val displayList = if (matched.isNotEmpty()) matched else all.take(8)
    var added = 0
    displayList.forEach { entry ->
      val ds = NoirAutofillDatasetBuilder.buildDataset(this, entry, parsed)
      if (ds != null) {
        responseBuilder.addDataset(ds)
        added += 1
      }
    }

    // Add quick "Search NOIR VAULT..." picker dataset when vault has entries
    if (all.size > added || matched.isEmpty()) {
      val pickerIntent = Intent(this, NoirAutofillAuthActivity::class.java).apply {
        putExtra(NoirAutofillAuthActivity.EXTRA_DOMAIN, parsed.webDomain.orEmpty())
        putExtra(NoirAutofillAuthActivity.EXTRA_PACKAGE, parsed.packageName.orEmpty())
        putExtra(NoirAutofillAuthActivity.EXTRA_PICKER_MODE, true)
      }
      val pi = PendingIntent.getActivity(
        this,
        request.id + 10_000,
        pickerIntent,
        PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_MUTABLE
      )
      val pickerPresentation = NoirAutofillDatasetBuilder.buildPresentation(
        this,
        "Browse all NOIR VAULT logins",
        "${all.size} encrypted entries available",
        "VAULT"
      )
      @Suppress("DEPRECATION")
      val pickerDataset = android.service.autofill.Dataset.Builder(pickerPresentation).apply {
        setAuthentication(pi.intentSender)
        parsed.allIds.forEach { id -> setValue(id, null) }
      }.build()
      responseBuilder.addDataset(pickerDataset)
    }

    callback.onSuccess(responseBuilder.build())
  }

  override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
    val structure = request.fillContexts.lastOrNull()?.structure
    if (structure == null) {
      callback.onFailure("No form data")
      return
    }
    val parsed = NoirAutofillDatasetBuilder.parseStructure(structure)
    val saved = VaultAutofillStore.queuePendingSave(
      context = this,
      title = parsed.webDomain ?: parsed.packageName ?: "New Login",
      username = parsed.submittedUsername,
      password = parsed.submittedPassword,
      webDomain = parsed.webDomain,
      packageName = parsed.packageName
    )
    if (saved) callback.onSuccess() else callback.onFailure("Nothing to save")
  }

  private fun attachSaveInfo(builder: FillResponse.Builder, parsed: ParsedAutofillFields) {
    val requiredIds = when {
      parsed.passwordIds.isNotEmpty() -> parsed.passwordIds
      parsed.usernameIds.isNotEmpty() -> parsed.usernameIds
      else -> return
    }
    val saveType = when {
      parsed.passwordIds.isNotEmpty() && parsed.usernameIds.isNotEmpty() ->
        SaveInfo.SAVE_DATA_TYPE_USERNAME or SaveInfo.SAVE_DATA_TYPE_PASSWORD
      parsed.passwordIds.isNotEmpty() -> SaveInfo.SAVE_DATA_TYPE_PASSWORD
      else -> SaveInfo.SAVE_DATA_TYPE_USERNAME
    }
    val saveBuilder = SaveInfo.Builder(saveType, requiredIds.toTypedArray())
    if (parsed.usernameIds.isNotEmpty() && parsed.passwordIds.isNotEmpty()) {
      saveBuilder.setOptionalIds(parsed.usernameIds.toTypedArray())
    }
    builder.setSaveInfo(saveBuilder.build())
  }
}
