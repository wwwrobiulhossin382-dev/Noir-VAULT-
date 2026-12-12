package com.example.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.vault.EncryptedEnvelope
import com.example.vault.GeneratorSettings
import com.example.vault.VaultCategory
import com.example.vault.VaultCrypto
import com.example.vault.VaultData
import kotlin.math.roundToInt

object VaultColors {
  val Bg = Color(0xFF0B0F17)
  val Surface1 = Color(0xFF121824)
  val Surface2 = Color(0xFF1A2233)
  val Surface3 = Color(0xFF222D42)
  val Border = Color(0x2894A3B8)
  val Text = Color(0xFFF1F5F9)
  val Muted = Color(0xFF94A3B8)
  val Dim = Color(0xFF64748B)
  val Emerald = Color(0xFF10B981)
  val EmeraldSoft = Color(0x2410B981)
  val OnEmerald = Color(0xFF042F2E)
  val Sky = Color(0xFF38BDF8)
  val SkySoft = Color(0x2438BDF8)
  val Amber = Color(0xFFF59E0B)
  val AmberSoft = Color(0x26F59E0B)
  val AmberText = Color(0xFFFDE68A)
  val Rose = Color(0xFFF43F5E)
  val RoseSoft = Color(0x26F43F5E)
  val RoseText = Color(0xFFFECDD3)
}

fun categoryIcon(category: VaultCategory): ImageVector = when (category) {
  VaultCategory.SOCIAL_MEDIA -> Icons.Default.Group
  VaultCategory.BANK -> Icons.Default.AccountBalance
  VaultCategory.WIFI -> Icons.Default.Wifi
  VaultCategory.EMAIL -> Icons.Default.Email
  VaultCategory.OTHER -> Icons.Default.Key
}

@Composable
fun vaultFieldColors() = OutlinedTextFieldDefaults.colors(
  focusedTextColor = VaultColors.Text,
  unfocusedTextColor = VaultColors.Text,
  focusedContainerColor = VaultColors.Bg,
  unfocusedContainerColor = VaultColors.Bg,
  focusedBorderColor = VaultColors.Emerald,
  unfocusedBorderColor = VaultColors.Border,
  focusedLabelColor = VaultColors.Emerald,
  unfocusedLabelColor = VaultColors.Muted,
  cursorColor = VaultColors.Emerald
)

@Composable
fun SecretOutlinedField(
  value: String,
  onValueChange: (String) -> Unit,
  label: String,
  modifier: Modifier = Modifier,
  placeholder: String = "",
  keyboardType: KeyboardType = KeyboardType.Password,
  imeAction: ImeAction = ImeAction.Next,
  onImeAction: (() -> Unit)? = null,
  monospace: Boolean = true,
  fieldTestTag: String = ""
) {
  var revealed by remember { mutableStateOf(false) }

  OutlinedTextField(
    value = value,
    onValueChange = onValueChange,
    modifier = modifier
      .fillMaxWidth()
      .then(if (fieldTestTag.isNotEmpty()) Modifier.testTag(fieldTestTag) else Modifier),
    label = { Text(label) },
    placeholder = if (placeholder.isNotEmpty()) { { Text(placeholder, color = VaultColors.Dim) } } else null,
    singleLine = true,
    textStyle = TextStyle(
      fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
      fontSize = 15.sp
    ),
    visualTransformation = if (revealed) VisualTransformation.None else PasswordVisualTransformation(),
    keyboardOptions = KeyboardOptions(
      keyboardType = keyboardType,
      autoCorrectEnabled = false,
      imeAction = imeAction
    ),
    keyboardActions = KeyboardActions(
      onDone = { onImeAction?.invoke() },
      onGo = { onImeAction?.invoke() }
    ),
    trailingIcon = {
      IconButton(
        onClick = { revealed = !revealed },
        modifier = Modifier.minimumInteractiveComponentSize()
      ) {
        Icon(
          imageVector = if (revealed) Icons.Default.VisibilityOff else Icons.Default.Visibility,
          contentDescription = if (revealed) "Hide $label" else "Show $label",
          tint = VaultColors.Muted
        )
      }
    },
    colors = vaultFieldColors(),
    shape = RoundedCornerShape(10.dp)
  )
}

@Composable
fun StrengthMeterBar(password: String, minHintChars: Int = 12) {
  val strength = remember(password) { VaultCrypto.evaluatePasswordStrength(password) }
  val activeColor = when (strength.score) {
    1 -> VaultColors.Rose
    2 -> VaultColors.Amber
    3 -> VaultColors.Sky
    4 -> VaultColors.Emerald
    else -> VaultColors.Surface3
  }

  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      for (i in 0 until 4) {
        Box(
          modifier = Modifier
            .weight(1f)
            .height(6.dp)
            .clip(CircleShape)
            .background(if (i < strength.score) activeColor else VaultColors.Surface3)
        )
      }
    }
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      Text(
        text = if (password.isNotEmpty()) "${strength.label} (${strength.bits} bits)" else "Strength",
        fontSize = 12.sp,
        color = if (password.isNotEmpty()) activeColor else VaultColors.Muted,
        fontWeight = FontWeight.SemiBold
      )
      Text(
        text = if (password.length >= minHintChars) "${password.length} chars" else "${password.length}/$minHintChars chars min",
        fontSize = 12.sp,
        color = VaultColors.Muted
      )
    }
  }
}

@Composable
fun VaultBadge(text: String, bgColor: Color, textColor: Color) {
  Box(
    modifier = Modifier
      .clip(CircleShape)
      .background(bgColor)
      .padding(horizontal = 8.dp, vertical = 3.dp)
  ) {
    Text(text = text, color = textColor, fontSize = 11.sp, fontWeight = FontWeight.Bold)
  }
}

@Composable
fun GeneratorPanel(
  settings: GeneratorSettings,
  onLengthChange: (Int) -> Unit,
  onToggleUpper: (Boolean) -> Unit,
  onToggleLower: (Boolean) -> Unit,
  onToggleNumbers: (Boolean) -> Unit,
  onToggleSymbols: (Boolean) -> Unit,
  onRegenerate: () -> Unit,
  onCopy: (String) -> Unit,
  onUsePassword: ((String) -> Unit)? = null
) {
  var revealed by remember { mutableStateOf(true) }

  Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(10.dp))
        .background(VaultColors.Bg)
        .border(1.dp, VaultColors.Border, RoundedCornerShape(10.dp))
        .padding(horizontal = 12.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      Text(
        text = if (revealed) settings.currentPassword else "•".repeat(settings.currentPassword.length),
        modifier = Modifier.weight(1f),
        fontFamily = FontFamily.Monospace,
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        color = VaultColors.Emerald
      )
      IconButton(onClick = { revealed = !revealed }) {
        Icon(
          imageVector = if (revealed) Icons.Default.VisibilityOff else Icons.Default.Visibility,
          contentDescription = if (revealed) "Hide generated password" else "Show generated password",
          tint = VaultColors.Muted
        )
      }
      IconButton(
        onClick = onRegenerate,
        modifier = Modifier.testTag("regenerate_password_button")
      ) {
        Icon(
          imageVector = Icons.Default.Refresh,
          contentDescription = "Generate new password",
          tint = VaultColors.Text
        )
      }
    }

    StrengthMeterBar(password = settings.currentPassword, minHintChars = 12)

    Column {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text("Length (8–64)", fontSize = 13.sp, color = VaultColors.Muted, fontWeight = FontWeight.SemiBold)
        VaultBadge("${settings.length} chars", VaultColors.EmeraldSoft, VaultColors.Emerald)
      }
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        OutlinedButton(
          onClick = { onLengthChange((settings.length - 1).coerceAtLeast(8)) },
          modifier = Modifier.size(44.dp),
          contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)
        ) {
          Text("−", fontSize = 18.sp, color = VaultColors.Text)
        }
        Slider(
          value = settings.length.toFloat(),
          onValueChange = { onLengthChange(it.roundToInt()) },
          valueRange = 8f..64f,
          modifier = Modifier.weight(1f),
          colors = SliderDefaults.colors(
            thumbColor = VaultColors.Emerald,
            activeTrackColor = VaultColors.Emerald,
            inactiveTrackColor = VaultColors.Surface3
          )
        )
        OutlinedButton(
          onClick = { onLengthChange((settings.length + 1).coerceAtMost(64)) },
          modifier = Modifier.size(44.dp),
          contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)
        ) {
          Text("+", fontSize = 18.sp, color = VaultColors.Text)
        }
      }
    }

    val toggleItems = listOf(
      Triple("Uppercase (A-Z)", settings.upper, onToggleUpper),
      Triple("Lowercase (a-z)", settings.lower, onToggleLower),
      Triple("Numbers (0-9)", settings.numbers, onToggleNumbers),
      Triple("Symbols (!@#\$)", settings.symbols, onToggleSymbols)
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      toggleItems.chunked(2).forEach { pair ->
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          pair.forEach { (label, checked, onChange) ->
            Surface(
              modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(10.dp))
                .clickable { onChange(!checked) },
              color = VaultColors.Surface2,
              shape = RoundedCornerShape(10.dp)
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
              ) {
                Text(label, fontSize = 12.sp, color = VaultColors.Text, fontWeight = FontWeight.Medium)
                Checkbox(
                  checked = checked,
                  onCheckedChange = onChange,
                  colors = CheckboxDefaults.colors(
                    checkedColor = VaultColors.Emerald,
                    checkmarkColor = VaultColors.OnEmerald
                  )
                )
              }
            }
          }
        }
      }
    }

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      OutlinedButton(
        onClick = { onCopy(settings.currentPassword) },
        modifier = Modifier
          .weight(1f)
          .height(48.dp)
          .testTag("copy_generated_password_button"),
        shape = RoundedCornerShape(10.dp)
      ) {
        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp), tint = VaultColors.Text)
        Spacer(Modifier.width(6.dp))
        Text("Copy", color = VaultColors.Text, fontWeight = FontWeight.SemiBold)
      }
      if (onUsePassword != null) {
        Button(
          onClick = { onUsePassword(settings.currentPassword) },
          modifier = Modifier
            .weight(1f)
            .height(48.dp)
            .testTag("use_generated_password_button"),
          colors = ButtonDefaults.buttonColors(
            containerColor = VaultColors.Emerald,
            contentColor = VaultColors.OnEmerald
          ),
          shape = RoundedCornerShape(10.dp)
        ) {
          Text("Use this password", fontWeight = FontWeight.Bold)
        }
      }
    }
  }
}

@Composable
fun DoubleWipeDialog(
  onDismiss: () -> Unit,
  onConfirmWipe: () -> Unit
) {
  var step by remember { mutableStateOf(1) }
  var typed by remember { mutableStateOf("") }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VaultColors.Surface1,
    titleContentColor = VaultColors.Text,
    textContentColor = VaultColors.Muted,
    title = { Text(if (step == 1) "Wipe All Data? (1 of 2)" else "Confirm Permanent Wipe (2 of 2)") },
    text = {
      if (step == 1) {
        Text("This will permanently erase your encrypted vault from local storage. Without a backup file, all saved passwords will be lost forever.")
      } else {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text("Type WIPE below to permanently delete all encrypted vault data.", color = VaultColors.RoseText)
          OutlinedTextField(
            value = typed,
            onValueChange = { typed = it },
            placeholder = { Text("Type WIPE", color = VaultColors.Dim) },
            singleLine = true,
            colors = vaultFieldColors(),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("wipe_confirm_input")
          )
        }
      }
    },
    confirmButton = {
      if (step == 1) {
        Button(
          onClick = { step = 2 },
          colors = ButtonDefaults.buttonColors(containerColor = VaultColors.Rose, contentColor = Color.White)
        ) {
          Text("Continue")
        }
      } else {
        Button(
          onClick = onConfirmWipe,
          enabled = typed.trim() == "WIPE",
          colors = ButtonDefaults.buttonColors(containerColor = VaultColors.Rose, contentColor = Color.White),
          modifier = Modifier.testTag("wipe_final_confirm_button")
        ) {
          Text("Erase Everything")
        }
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text("Cancel", color = VaultColors.Muted)
      }
    }
  )
}

@Composable
fun ImportBackupDialogs(
  envelope: EncryptedEnvelope?,
  decryptedData: VaultData?,
  error: String?,
  isBusy: Boolean,
  onDecrypt: (String) -> Unit,
  onApply: (replaceAll: Boolean) -> Unit,
  onCancel: () -> Unit
) {
  if (envelope != null && decryptedData == null) {
    var password by remember { mutableStateOf("") }
    AlertDialog(
      onDismissRequest = onCancel,
      containerColor = VaultColors.Surface1,
      titleContentColor = VaultColors.Text,
      textContentColor = VaultColors.Muted,
      title = { Text("Decrypt Backup File") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text("Backup validated (Schema v${envelope.version}). Enter the master password used when this backup was created.")
          SecretOutlinedField(
            value = password,
            onValueChange = { password = it },
            label = "Backup Master Password",
            imeAction = ImeAction.Done,
            onImeAction = { if (!isBusy) onDecrypt(password) }
          )
          if (error != null) {
            Text(error, color = VaultColors.Rose, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
          }
        }
      },
      confirmButton = {
        Button(
          onClick = { onDecrypt(password) },
          enabled = !isBusy,
          colors = ButtonDefaults.buttonColors(containerColor = VaultColors.Emerald, contentColor = VaultColors.OnEmerald)
        ) {
          Text(if (isBusy) "Decrypting..." else "Decrypt")
        }
      },
      dismissButton = {
        TextButton(onClick = onCancel, enabled = !isBusy) {
          Text("Cancel", color = VaultColors.Muted)
        }
      }
    )
  } else if (decryptedData != null) {
    AlertDialog(
      onDismissRequest = onCancel,
      containerColor = VaultColors.Surface1,
      titleContentColor = VaultColors.Text,
      textContentColor = VaultColors.Muted,
      title = { Text("Import Mode") },
      text = {
        Text("Decrypted ${decryptedData.entries.size} entries from backup. Choose whether to merge into your current vault or replace all existing entries.")
      },
      confirmButton = {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(onClick = { onApply(false) }) {
            Text("Merge", color = VaultColors.Text)
          }
          Button(
            onClick = { onApply(true) },
            colors = ButtonDefaults.buttonColors(containerColor = VaultColors.Rose, contentColor = Color.White)
          ) {
            Text("Replace All")
          }
        }
      },
      dismissButton = {
        TextButton(onClick = onCancel) {
          Text("Cancel", color = VaultColors.Muted)
        }
      }
    )
  }
}
