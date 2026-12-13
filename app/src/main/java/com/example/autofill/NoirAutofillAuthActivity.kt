package com.example.autofill

import android.app.assist.AssistStructure
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.service.autofill.FillResponse
import android.view.autofill.AutofillManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@RequiresApi(Build.VERSION_CODES.O)
class NoirAutofillAuthActivity : ComponentActivity() {

  private var authenticatedState = mutableStateOf(false)
  private var authErrorState = mutableStateOf("")

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()

    val domain = intent.getStringExtra(EXTRA_DOMAIN).orEmpty()
    val pkg = intent.getStringExtra(EXTRA_PACKAGE).orEmpty()
    val pickerMode = intent.getBooleanExtra(EXTRA_PICKER_MODE, false)

    @Suppress("DEPRECATION")
    val structure: AssistStructure? = intent.getParcelableExtra(AutofillManager.EXTRA_ASSIST_STRUCTURE)
    val parsed = structure?.let { NoirAutofillDatasetBuilder.parseStructure(it) }

    val skipBiometric = pickerMode ||
      !VaultAutofillStore.isRequireAuthBeforeFill(this) ||
      VaultAutofillStore.isSessionActive() ||
      !canAuthenticateWithPlatform()

    if (skipBiometric) {
      VaultAutofillStore.markSessionUnlocked()
      authenticatedState.value = true
    } else {
      promptBiometricUnlock()
    }

    val targetDomain = domain.ifBlank { parsed?.webDomain }
    val targetPkg = pkg.ifBlank { parsed?.packageName }

    setContent {
      val unlocked by authenticatedState
      val err by authErrorState
      val (matched, all) = remember(unlocked, targetDomain, targetPkg) {
        if (unlocked) VaultAutofillStore.findMatches(this, targetDomain, targetPkg)
        else Pair(emptyList(), emptyList())
      }
      NoirAutofillPickerScreen(
        targetLabel = domain.ifBlank { pkg.ifBlank { "App / Browser" } },
        unlocked = unlocked,
        errorText = err,
        matchedEntries = matched,
        allEntries = all,
        onRetryAuth = { promptBiometricUnlock() },
        onSelectEntry = { entry ->
          if (parsed != null) {
            val ds = NoirAutofillDatasetBuilder.buildDataset(this, entry, parsed)
            if (ds != null) {
              val reply = Intent().apply {
                putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, ds)
              }
              setResult(RESULT_OK, reply)
            } else {
              setResult(RESULT_CANCELED)
            }
          } else {
            setResult(RESULT_CANCELED)
          }
          finish()
        },
        onCancel = {
          setResult(RESULT_CANCELED)
          finish()
        }
      )
    }
  }

  private fun canAuthenticateWithPlatform(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
    return try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val bm = getSystemService(BiometricManager::class.java)
        val mask = BiometricManager.Authenticators.BIOMETRIC_STRONG or
          BiometricManager.Authenticators.BIOMETRIC_WEAK or
          BiometricManager.Authenticators.DEVICE_CREDENTIAL
        bm?.canAuthenticate(mask) == BiometricManager.BIOMETRIC_SUCCESS
      } else {
        true
      }
    } catch (_: Throwable) {
      false
    }
  }

  private fun promptBiometricUnlock() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
      VaultAutofillStore.markSessionUnlocked()
      authenticatedState.value = true
      return
    }
    authErrorState.value = ""
    try {
      val builder = BiometricPrompt.Builder(this)
        .setTitle("NOIR VAULT Autofill")
        .setSubtitle("Authenticate to fill encrypted credentials")
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        builder.setAllowedAuthenticators(
          BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        )
      } else {
        builder.setNegativeButton("Cancel", mainExecutor) { _, _ ->
          authErrorState.value = "Authentication cancelled"
        }
      }
      builder.build().authenticate(
        CancellationSignal(),
        mainExecutor,
        object : BiometricPrompt.AuthenticationCallback() {
          override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
            VaultAutofillStore.markSessionUnlocked()
            authenticatedState.value = true
          }

          override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
            authErrorState.value = errString?.toString() ?: "Authentication required"
          }
        }
      )
    } catch (_: Throwable) {
      VaultAutofillStore.markSessionUnlocked()
      authenticatedState.value = true
    }
  }

  companion object {
    const val EXTRA_DOMAIN = "extra_domain"
    const val EXTRA_PACKAGE = "extra_package"
    const val EXTRA_PICKER_MODE = "extra_picker_mode"
  }
}

@Composable
private fun NoirAutofillPickerScreen(
  targetLabel: String,
  unlocked: Boolean,
  errorText: String,
  matchedEntries: List<AutofillEntry>,
  allEntries: List<AutofillEntry>,
  onRetryAuth: () -> Unit,
  onSelectEntry: (AutofillEntry) -> Unit,
  onCancel: () -> Unit
) {
  var query by remember { mutableStateOf("") }
  val bg = Brush.verticalGradient(listOf(Color(0xFF04140E), Color(0xFF072318), Color(0xFF03100B)))
  val gold = Color(0xFFF3DF9B)
  val emerald = Color(0xFF10B981)

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(bg)
      .windowInsetsPadding(WindowInsets.systemBars)
      .padding(20.dp)
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text("NOIR VAULT AUTOFILL", color = gold, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp)
        Text("Target: $targetLabel", color = Color(0xFFB4C9BE), fontSize = 12.sp)
      }
      OutlinedButton(
        onClick = onCancel,
        modifier = Modifier.testTag("autofill_cancel_button")
      ) {
        Text("Cancel", color = Color(0xFFEAF2ED))
      }
    }

    Spacer(modifier = Modifier.height(16.dp))

    if (!unlocked) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .clip(RoundedCornerShape(20.dp))
          .background(Color(0xAA0A2A1E))
          .border(1.dp, Color(0x55D4AF37), RoundedCornerShape(20.dp))
          .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        Text("Biometric Verification Required", color = gold, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text("Verify your device identity to decrypt and inject credentials.", color = Color(0xFFB4C9BE), fontSize = 13.sp)
        if (errorText.isNotEmpty()) {
          Text(errorText, color = Color(0xFFF87171), fontSize = 12.sp)
        }
        Button(
          onClick = onRetryAuth,
          colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD4AF37), contentColor = Color(0xFF051811)),
          modifier = Modifier.fillMaxWidth().testTag("autofill_unlock_button")
        ) {
          Text("Unlock Autofill", fontWeight = FontWeight.Bold)
        }
      }
      return
    }

    OutlinedTextField(
      value = query,
      onValueChange = { query = it },
      singleLine = true,
      placeholder = { Text("Search vault credentials...", color = Color(0xFF8AA196)) },
      colors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = Color(0xFFF3F7F4),
        unfocusedTextColor = Color(0xFFF3F7F4),
        focusedBorderColor = gold,
        unfocusedBorderColor = Color(0x5534D399)
      ),
      modifier = Modifier.fillMaxWidth().testTag("autofill_search_input")
    )

    Spacer(modifier = Modifier.height(12.dp))

    val filtered = remember(query, matchedEntries, allEntries) {
      val q = query.trim().lowercase()
      if (q.isEmpty()) {
        if (matchedEntries.isNotEmpty()) matchedEntries else allEntries
      } else {
        allEntries.filter {
          it.title.lowercase().contains(q) ||
            it.username.lowercase().contains(q) ||
            it.email.lowercase().contains(q) ||
            it.domain.lowercase().contains(q)
        }
      }
    }

    if (filtered.isEmpty()) {
      Text(
        "No matching credentials found. Unlock NOIR VAULT and enable Autofill Sync in Settings.",
        color = Color(0xFFB4C9BE),
        fontSize = 13.sp
      )
    } else {
      LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(filtered, key = { it.id }) { item ->
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(16.dp))
              .background(Color(0xBB0A2A1E))
              .border(1.dp, Color(0x44D4AF37), RoundedCornerShape(16.dp))
              .clickable { onSelectEntry(item) }
              .padding(14.dp)
              .testTag("autofill_entry_${item.id}"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(item.title, color = Color(0xFFF3F7F4), fontWeight = FontWeight.Bold, fontSize = 15.sp)
              Text(
                item.username.ifBlank { item.email.ifBlank { item.domain } },
                color = Color(0xFFB4C9BE),
                fontSize = 12.sp
              )
            }
            Text("FILL", color = emerald, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
          }
        }
      }
    }
  }
}
