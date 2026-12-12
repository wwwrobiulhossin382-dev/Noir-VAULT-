package com.example.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun SetupVaultScreen(
  isBusy: Boolean,
  onCreateVault: (String, onError: (String) -> Unit) -> Unit,
  onRestoreBackup: () -> Unit
) {
  var password by remember { mutableStateOf("") }
  var confirm by remember { mutableStateOf("") }
  var acknowledged by remember { mutableStateOf(false) }
  var errorMsg by remember { mutableStateOf<String?>(null) }

  val canSubmit = !isBusy && password.length >= 12 && password == confirm && acknowledged

  Box(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(16.dp),
    contentAlignment = Alignment.Center
  ) {
    Column(
      modifier = Modifier
        .widthIn(max = 560.dp)
        .fillMaxWidth()
        .clip(RoundedCornerShape(16.dp))
        .background(VaultColors.Surface1)
        .border(1.dp, VaultColors.Border, RoundedCornerShape(16.dp))
        .padding(18.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Create Master Password", fontSize = 21.sp, fontWeight = FontWeight.Bold, color = VaultColors.Text)
        Text(
          "All secrets are encrypted locally with AES-256-GCM before touching storage.",
          fontSize = 13.sp,
          color = VaultColors.Muted
        )
      }

      Row(
        modifier = Modifier
          .fillMaxWidth()
          .clip(RoundedCornerShape(10.dp))
          .background(VaultColors.AmberSoft)
          .border(1.dp, Color(0x59F59E0B), RoundedCornerShape(10.dp))
          .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
      ) {
        Icon(Icons.Default.Warning, contentDescription = "Warning", tint = VaultColors.Amber, modifier = Modifier.size(20.dp))
        Text(
          "If you forget this password, your data CANNOT be recovered. Write it on paper.",
          fontSize = 13.sp,
          color = VaultColors.AmberText,
          fontWeight = FontWeight.Medium
        )
      }

      SecretOutlinedField(
        value = password,
        onValueChange = {
          password = it
          errorMsg = if (confirm.isNotEmpty() && confirm != it) "Passwords do not match." else null
        },
        label = "Master Password (min 12 chars)",
        placeholder = "At least 12 characters",
        fieldTestTag = "setup_master_input"
      )

      StrengthMeterBar(password = password, minHintChars = 12)

      SecretOutlinedField(
        value = confirm,
        onValueChange = {
          confirm = it
          errorMsg = if (it.isNotEmpty() && password != it) "Passwords do not match." else null
        },
        label = "Confirm Master Password",
        placeholder = "Re-enter master password",
        imeAction = ImeAction.Done,
        onImeAction = {
          if (canSubmit) {
            onCreateVault(password) { errorMsg = it }
          }
        },
        fieldTestTag = "setup_confirm_input"
      )

      Surface(
        modifier = Modifier
          .fillMaxWidth()
          .clip(RoundedCornerShape(10.dp))
          .clickable { acknowledged = !acknowledged },
        color = VaultColors.Surface2,
        shape = RoundedCornerShape(10.dp)
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Checkbox(
            checked = acknowledged,
            onCheckedChange = { acknowledged = it },
            colors = CheckboxDefaults.colors(
              checkedColor = VaultColors.Emerald,
              checkmarkColor = VaultColors.OnEmerald
            ),
            modifier = Modifier.testTag("setup_ack_checkbox")
          )
          Text(
            "I understand that if I forget this password, my data CANNOT be recovered.",
            fontSize = 13.sp,
            color = VaultColors.Text
          )
        }
      }

      if (errorMsg != null) {
        Text(errorMsg!!, color = VaultColors.RoseText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
      }

      Button(
        onClick = { onCreateVault(password) { errorMsg = it } },
        enabled = canSubmit,
        modifier = Modifier
          .fillMaxWidth()
          .height(50.dp)
          .testTag("create_vault_button"),
        colors = ButtonDefaults.buttonColors(
          containerColor = VaultColors.Emerald,
          contentColor = VaultColors.OnEmerald
        ),
        shape = RoundedCornerShape(10.dp)
      ) {
        Text(
          text = if (isBusy) "Deriving key (600,000 PBKDF2)..." else "Create Encrypted Vault",
          fontWeight = FontWeight.Bold
        )
      }

      HorizontalDivider(color = VaultColors.Border)

      OutlinedButton(
        onClick = onRestoreBackup,
        modifier = Modifier
          .fillMaxWidth()
          .height(48.dp)
          .testTag("setup_restore_button"),
        shape = RoundedCornerShape(10.dp)
      ) {
        Icon(Icons.Default.UploadFile, contentDescription = null, tint = VaultColors.Text, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("Restore from Encrypted Backup", color = VaultColors.Text, fontWeight = FontWeight.SemiBold)
      }
    }
  }
}

@Composable
fun UnlockVaultScreen(
  isBusy: Boolean,
  authError: String?,
  noticeMessage: String?,
  lockoutSecondsRemaining: Int,
  onUnlock: (String) -> Unit,
  onRestoreBackup: () -> Unit,
  onWipeRequested: () -> Unit
) {
  var password by remember { mutableStateOf("") }
  val lockedOut = lockoutSecondsRemaining > 0

  Box(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(16.dp),
    contentAlignment = Alignment.Center
  ) {
    Column(
      modifier = Modifier
        .widthIn(max = 560.dp)
        .fillMaxWidth()
        .clip(RoundedCornerShape(16.dp))
        .background(VaultColors.Surface1)
        .border(1.dp, VaultColors.Border, RoundedCornerShape(16.dp))
        .padding(18.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Unlock Your Vault", fontSize = 21.sp, fontWeight = FontWeight.Bold, color = VaultColors.Text)
        Text("Enter your master password to decrypt locally.", fontSize = 13.sp, color = VaultColors.Muted)
      }

      if (noticeMessage != null) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(VaultColors.SkySoft)
            .border(1.dp, Color(0x5938BDF8), RoundedCornerShape(10.dp))
            .padding(12.dp)
        ) {
          Text(noticeMessage, fontSize = 13.sp, color = Color(0xFFBAE6FD))
        }
      }

      SecretOutlinedField(
        value = password,
        onValueChange = { password = it },
        label = "Master Password",
        placeholder = "Enter master password",
        imeAction = ImeAction.Done,
        onImeAction = {
          if (!isBusy && !lockedOut) {
            val attempt = password
            password = ""
            onUnlock(attempt)
          }
        },
        fieldTestTag = "unlock_master_input"
      )

      if (lockedOut) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(VaultColors.RoseSoft)
            .padding(12.dp)
        ) {
          Text(
            "Incorrect password. Wait ${lockoutSecondsRemaining}s before retrying.",
            color = VaultColors.RoseText,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
          )
        }
      } else if (authError != null) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(VaultColors.RoseSoft)
            .padding(12.dp)
        ) {
          Text(authError, color = VaultColors.RoseText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
      }

      Button(
        onClick = {
          val attempt = password
          password = ""
          onUnlock(attempt)
        },
        enabled = !isBusy && !lockedOut,
        modifier = Modifier
          .fillMaxWidth()
          .height(50.dp)
          .testTag("unlock_vault_button"),
        colors = ButtonDefaults.buttonColors(
          containerColor = VaultColors.Emerald,
          contentColor = VaultColors.OnEmerald
        ),
        shape = RoundedCornerShape(10.dp)
      ) {
        Text(
          text = when {
            lockedOut -> "Wait ${lockoutSecondsRemaining}s..."
            isBusy -> "Decrypting..."
            else -> "Unlock Vault"
          },
          fontWeight = FontWeight.Bold
        )
      }

      HorizontalDivider(color = VaultColors.Border)

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        OutlinedButton(
          onClick = onRestoreBackup,
          modifier = Modifier
            .weight(1f)
            .height(48.dp)
            .testTag("unlock_restore_button"),
          shape = RoundedCornerShape(10.dp)
        ) {
          Icon(Icons.Default.UploadFile, contentDescription = null, tint = VaultColors.Text, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(6.dp))
          Text("Restore", color = VaultColors.Text)
        }
        OutlinedButton(
          onClick = onWipeRequested,
          modifier = Modifier
            .weight(1f)
            .height(48.dp)
            .testTag("unlock_wipe_button"),
          shape = RoundedCornerShape(10.dp)
        ) {
          Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = VaultColors.Rose, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(6.dp))
          Text("Wipe Vault", color = VaultColors.RoseText)
        }
      }
    }
  }
}

@Composable
fun CorruptVaultScreen(
  reason: String,
  onRestoreBackup: () -> Unit,
  onWipeRequested: () -> Unit
) {
  Box(
    modifier = Modifier
      .fillMaxSize()
      .padding(16.dp),
    contentAlignment = Alignment.Center
  ) {
    Column(
      modifier = Modifier
        .widthIn(max = 560.dp)
        .fillMaxWidth()
        .clip(RoundedCornerShape(16.dp))
        .background(VaultColors.Surface1)
        .border(1.dp, VaultColors.Border, RoundedCornerShape(16.dp))
        .padding(18.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
      Text("Vault Data Error", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = VaultColors.Text)
      Text(
        "Stored vault data could not be validated ($reason).",
        fontSize = 13.sp,
        color = VaultColors.RoseText
      )
      OutlinedButton(
        onClick = onRestoreBackup,
        modifier = Modifier
          .fillMaxWidth()
          .height(48.dp)
      ) {
        Text("Restore from Encrypted Backup", color = VaultColors.Text)
      }
      Button(
        onClick = onWipeRequested,
        modifier = Modifier
          .fillMaxWidth()
          .height(48.dp),
        colors = ButtonDefaults.buttonColors(containerColor = VaultColors.Rose, contentColor = Color.White)
      ) {
        Text("Wipe Corrupt Data & Start Fresh")
      }
    }
  }
}
