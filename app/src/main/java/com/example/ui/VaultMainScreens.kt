package com.example.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.vault.CURRENT_SCHEMA_VERSION
import com.example.vault.GeneratorSettings
import com.example.vault.KDF_ITERATIONS
import com.example.vault.MainTab
import com.example.vault.VaultCategory
import com.example.vault.VaultCrypto
import com.example.vault.VaultEntry
import com.example.vault.VaultSort
import com.example.vault.VaultUiState
import com.example.vault.VaultViewModel
import com.example.vault.WifiSecurity
import java.text.DateFormat
import java.util.Date

@Composable
fun VaultUnlockedTabContent(
  state: VaultUiState,
  viewModel: VaultViewModel,
  onSelectEntry: (VaultEntry) -> Unit,
  onAddEntry: () -> Unit,
  onExportBackup: () -> Unit,
  onImportBackup: () -> Unit,
  onOpenChangeMaster: () -> Unit,
  onOpenWipeDialog: () -> Unit
) {
  when (state.activeTab) {
    MainTab.VAULT -> VaultListTab(
      state = state,
      onSearchChange = viewModel::setSearchQuery,
      onCategoryChange = viewModel::setCategoryFilter,
      onSortChange = viewModel::setSort,
      onDismissBanner = viewModel::dismissBackupBanner,
      onExportBackup = onExportBackup,
      onToggleFavorite = viewModel::toggleFavorite,
      onCopyPassword = { pwd -> viewModel.copySecretWithAutoClear(pwd, "Password") },
      onSelectEntry = onSelectEntry,
      onAddEntry = onAddEntry
    )
    MainTab.GENERATOR -> GeneratorTab(state = state, viewModel = viewModel)
    MainTab.SETTINGS -> SettingsTab(
      entryCount = state.entries.size,
      onExportBackup = onExportBackup,
      onImportBackup = onImportBackup,
      onOpenChangeMaster = onOpenChangeMaster,
      onOpenWipeDialog = onOpenWipeDialog
    )
  }
}

@Composable
private fun VaultListTab(
  state: VaultUiState,
  onSearchChange: (String) -> Unit,
  onCategoryChange: (VaultCategory?) -> Unit,
  onSortChange: (VaultSort) -> Unit,
  onDismissBanner: () -> Unit,
  onExportBackup: () -> Unit,
  onToggleFavorite: (String) -> Unit,
  onCopyPassword: (String) -> Unit,
  onSelectEntry: (VaultEntry) -> Unit,
  onAddEntry: () -> Unit
) {
  val filtered = remember(state.entries, state.searchQuery, state.filterCategory, state.sortBy) {
    val q = state.searchQuery.trim().lowercase()
    val matching = state.entries.filter { e ->
      (state.filterCategory == null || e.category == state.filterCategory) &&
        (q.isEmpty() ||
          e.title.lowercase().contains(q) ||
          e.username.lowercase().contains(q) ||
          e.url.lowercase().contains(q) ||
          e.ssid.lowercase().contains(q))
    }
    when (state.sortBy) {
      VaultSort.FAVORITES -> matching.sortedWith(compareByDescending<VaultEntry> { it.favorite }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title })
      VaultSort.AZ -> matching.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
      VaultSort.RECENT -> matching.sortedByDescending { it.updatedAt }
    }
  }

  var sortMenuOpen by remember { mutableStateOf(false) }

  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    if (state.changesSinceBackup >= 10 && !state.backupBannerDismissed) {
      item {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(VaultColors.AmberSoft)
            .border(1.dp, Color(0x59F59E0B), RoundedCornerShape(14.dp))
            .padding(12.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Text(
            text = "Reminder: ${state.changesSinceBackup} changes since last backup.",
            color = VaultColors.AmberText,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f)
          )
          OutlinedButton(
            onClick = onExportBackup,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
          ) {
            Text("Export", color = VaultColors.AmberText, fontSize = 12.sp, fontWeight = FontWeight.Bold)
          }
          IconButton(onClick = onDismissBanner) {
            Icon(Icons.Default.Close, contentDescription = "Dismiss reminder", tint = VaultColors.AmberText)
          }
        }
      }
    }

    item {
      OutlinedTextField(
        value = state.searchQuery,
        onValueChange = onSearchChange,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("vault_search_input"),
        placeholder = { Text("Search title, username, URL, SSID...", color = VaultColors.Dim) },
        singleLine = true,
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = VaultColors.Dim) },
        trailingIcon = if (state.searchQuery.isNotEmpty()) {
          {
            IconButton(onClick = { onSearchChange("") }) {
              Icon(Icons.Default.Close, contentDescription = "Clear search", tint = VaultColors.Muted)
            }
          }
        } else null,
        colors = vaultFieldColors(),
        shape = RoundedCornerShape(12.dp)
      )
    }

    item {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        FilterChip(
          selected = state.filterCategory == null,
          onClick = { onCategoryChange(null) },
          label = { Text("All") },
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = VaultColors.EmeraldSoft,
            selectedLabelColor = VaultColors.Emerald,
            containerColor = VaultColors.Surface1,
            labelColor = VaultColors.Muted
          ),
          modifier = Modifier.minimumInteractiveComponentSize()
        )
        VaultCategory.entries.forEach { cat ->
          FilterChip(
            selected = state.filterCategory == cat,
            onClick = { onCategoryChange(cat) },
            leadingIcon = {
              Icon(
                imageVector = categoryIcon(cat),
                contentDescription = null,
                modifier = Modifier.size(16.dp)
              )
            },
            label = { Text(cat.label) },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = VaultColors.EmeraldSoft,
              selectedLabelColor = VaultColors.Emerald,
              selectedLeadingIconColor = VaultColors.Emerald,
              containerColor = VaultColors.Surface1,
              labelColor = VaultColors.Muted,
              iconColor = VaultColors.Muted
            ),
            modifier = Modifier.minimumInteractiveComponentSize()
          )
        }
      }
    }

    item {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text(
          text = "${filtered.size} ${if (filtered.size == 1) "entry" else "entries"}",
          color = VaultColors.Muted,
          fontSize = 13.sp,
          fontWeight = FontWeight.SemiBold
        )
        Box {
          OutlinedButton(
            onClick = { sortMenuOpen = true },
            shape = RoundedCornerShape(10.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
          ) {
            Text("Sort: ${state.sortBy.label}", color = VaultColors.Text, fontSize = 13.sp)
          }
          DropdownMenu(
            expanded = sortMenuOpen,
            onDismissRequest = { sortMenuOpen = false },
            containerColor = VaultColors.Surface2
          ) {
            VaultSort.entries.forEach { sortOpt ->
              DropdownMenuItem(
                text = { Text(sortOpt.label, color = VaultColors.Text) },
                onClick = {
                  onSortChange(sortOpt)
                  sortMenuOpen = false
                }
              )
            }
          }
        }
      }
    }

    if (filtered.isEmpty()) {
      item {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(VaultColors.Surface1)
            .border(1.dp, VaultColors.Border, RoundedCornerShape(14.dp))
            .padding(28.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Icon(Icons.Default.Shield, contentDescription = null, tint = VaultColors.Emerald, modifier = Modifier.size(40.dp))
          Text(
            text = if (state.entries.isEmpty()) "No Passwords Saved Yet" else "No Matches Found",
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp,
            color = VaultColors.Text
          )
          Text(
            text = if (state.entries.isEmpty()) "Your vault is empty. Tap + to store your first password securely." else "No entries match your search or category filter.",
            fontSize = 13.sp,
            color = VaultColors.Muted
          )
          if (state.entries.isEmpty()) {
            Button(
              onClick = onAddEntry,
              colors = ButtonDefaults.buttonColors(containerColor = VaultColors.Emerald, contentColor = VaultColors.OnEmerald)
            ) {
              Text("+ Add First Entry", fontWeight = FontWeight.Bold)
            }
          }
        }
      }
    } else {
      items(filtered, key = { it.id }) { entry ->
        val isReused = entry.password.isNotEmpty() && state.reusedPasswords.contains(entry.password)
        val isWeak = entry.password.isNotEmpty() && VaultCrypto.evaluatePasswordStrength(entry.password).isWeak
        val subtitle = if (entry.category == VaultCategory.WIFI && entry.ssid.isNotEmpty()) {
          "SSID: ${entry.ssid} • ${entry.wifiSecurity.label}"
        } else {
          entry.username.ifEmpty { entry.url.ifEmpty { entry.category.label } }
        }

        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(VaultColors.Surface1)
            .border(1.dp, VaultColors.Border, RoundedCornerShape(14.dp))
            .clickable { onSelectEntry(entry) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Box(
            modifier = Modifier
              .size(44.dp)
              .clip(RoundedCornerShape(12.dp))
              .background(VaultColors.Surface2),
            contentAlignment = Alignment.Center
          ) {
            Icon(categoryIcon(entry.category), contentDescription = entry.category.label, tint = VaultColors.Sky)
          }

          Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              Text(
                text = entry.title,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = VaultColors.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
              )
              if (isReused) VaultBadge("Reused", VaultColors.AmberSoft, VaultColors.Amber)
              if (isWeak) VaultBadge("Weak", VaultColors.RoseSoft, VaultColors.Rose)
            }
            Text(
              text = subtitle,
              fontSize = 13.sp,
              color = VaultColors.Muted,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
          }

          IconButton(
            onClick = { onToggleFavorite(entry.id) },
            modifier = Modifier.minimumInteractiveComponentSize()
          ) {
            Icon(
              imageVector = if (entry.favorite) Icons.Default.Star else Icons.Default.StarBorder,
              contentDescription = if (entry.favorite) "Unfavorite ${entry.title}" else "Favorite ${entry.title}",
              tint = if (entry.favorite) VaultColors.Amber else VaultColors.Dim
            )
          }
          IconButton(
            onClick = { onCopyPassword(entry.password) },
            modifier = Modifier.minimumInteractiveComponentSize()
          ) {
            Icon(
              imageVector = Icons.Default.ContentCopy,
              contentDescription = "Copy password for ${entry.title}",
              tint = VaultColors.Muted
            )
          }
        }
      }
    }
  }
}

@Composable
private fun GeneratorTab(state: VaultUiState, viewModel: VaultViewModel) {
  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(16.dp)
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(14.dp))
        .background(VaultColors.Surface1)
        .border(1.dp, VaultColors.Border, RoundedCornerShape(14.dp))
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Password Generator", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = VaultColors.Text)
        Text(
          "Cryptographically random using SecureRandom rejection sampling.",
          fontSize = 13.sp,
          color = VaultColors.Muted
        )
      }
      GeneratorPanel(
        settings = state.generator,
        onLengthChange = { viewModel.updateGenerator(length = it) },
        onToggleUpper = { viewModel.updateGenerator(upper = it) },
        onToggleLower = { viewModel.updateGenerator(lower = it) },
        onToggleNumbers = { viewModel.updateGenerator(numbers = it) },
        onToggleSymbols = { viewModel.updateGenerator(symbols = it) },
        onRegenerate = viewModel::regeneratePassword,
        onCopy = { pwd -> viewModel.copySecretWithAutoClear(pwd, "Password") }
      )
    }
  }
}

@Composable
private fun SettingsTab(
  entryCount: Int,
  onExportBackup: () -> Unit,
  onImportBackup: () -> Unit,
  onOpenChangeMaster: () -> Unit,
  onOpenWipeDialog: () -> Unit
) {
  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 96.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp)
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(14.dp))
        .background(VaultColors.Surface1)
        .border(1.dp, VaultColors.Border, RoundedCornerShape(14.dp))
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      Text("Vault Security & Status", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = VaultColors.Text)
      Text("Entries stored: $entryCount", fontSize = 13.sp, color = VaultColors.Text)
      Text(
        "Schema v$CURRENT_SCHEMA_VERSION • AES-256-GCM • PBKDF2-SHA256 (${KDF_ITERATIONS} iterations)",
        fontSize = 12.sp,
        color = VaultColors.Muted
      )
    }

    Column(
      modifier = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(14.dp))
        .background(VaultColors.Surface1)
        .border(1.dp, VaultColors.Border, RoundedCornerShape(14.dp))
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      Text("Encrypted Backup & Restore", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = VaultColors.Text)
      Text(
        "Exports remain encrypted with your master password. Plaintext is never written.",
        fontSize = 13.sp,
        color = VaultColors.Muted
      )
      OutlinedButton(
        onClick = onExportBackup,
        modifier = Modifier
          .fillMaxWidth()
          .height(48.dp)
          .testTag("export_backup_button"),
        shape = RoundedCornerShape(10.dp)
      ) {
        Icon(Icons.Default.Download, contentDescription = null, tint = VaultColors.Text, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("Export Encrypted Backup (.json)", color = VaultColors.Text, fontWeight = FontWeight.SemiBold)
      }
      OutlinedButton(
        onClick = onImportBackup,
        modifier = Modifier
          .fillMaxWidth()
          .height(48.dp)
          .testTag("import_backup_button"),
        shape = RoundedCornerShape(10.dp)
      ) {
        Icon(Icons.Default.UploadFile, contentDescription = null, tint = VaultColors.Text, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("Import Encrypted Backup (.json)", color = VaultColors.Text, fontWeight = FontWeight.SemiBold)
      }
    }

    Column(
      modifier = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(14.dp))
        .background(VaultColors.Surface1)
        .border(1.dp, VaultColors.Border, RoundedCornerShape(14.dp))
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      Text("Account & Danger Zone", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = VaultColors.Text)
      OutlinedButton(
        onClick = onOpenChangeMaster,
        modifier = Modifier
          .fillMaxWidth()
          .height(48.dp)
          .testTag("change_master_button"),
        shape = RoundedCornerShape(10.dp)
      ) {
        Text("Change Master Password", color = VaultColors.Text, fontWeight = FontWeight.SemiBold)
      }
      Button(
        onClick = onOpenWipeDialog,
        modifier = Modifier
          .fillMaxWidth()
          .height(48.dp)
          .testTag("settings_wipe_button"),
        colors = ButtonDefaults.buttonColors(containerColor = VaultColors.RoseSoft, contentColor = VaultColors.RoseText),
        shape = RoundedCornerShape(10.dp)
      ) {
        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("Wipe All Data", fontWeight = FontWeight.SemiBold)
      }
    }
  }
}

@Composable
fun EntryDetailDialog(
  entry: VaultEntry,
  isReused: Boolean,
  onToggleFavorite: () -> Unit,
  onCopy: (value: String, label: String) -> Unit,
  onEdit: () -> Unit,
  onDelete: () -> Unit,
  onDismiss: () -> Unit
) {
  var confirmDelete by remember { mutableStateOf(false) }
  val isWeak = entry.password.isNotEmpty() && VaultCrypto.evaluatePasswordStrength(entry.password).isWeak

  if (confirmDelete) {
    AlertDialog(
      onDismissRequest = { confirmDelete = false },
      containerColor = VaultColors.Surface1,
      titleContentColor = VaultColors.Text,
      textContentColor = VaultColors.Muted,
      title = { Text("Delete Entry") },
      text = { Text("Delete \"${entry.title}\"? This action cannot be undone.") },
      confirmButton = {
        Button(
          onClick = {
            confirmDelete = false
            onDelete()
          },
          colors = ButtonDefaults.buttonColors(containerColor = VaultColors.Rose, contentColor = Color.White)
        ) {
          Text("Delete")
        }
      },
      dismissButton = {
        TextButton(onClick = { confirmDelete = false }) { Text("Cancel", color = VaultColors.Muted) }
      }
    )
    return
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VaultColors.Surface1,
    titleContentColor = VaultColors.Text,
    title = {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
      ) {
        Text(entry.title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        IconButton(onClick = onToggleFavorite) {
          Icon(
            imageVector = if (entry.favorite) Icons.Default.Star else Icons.Default.StarBorder,
            contentDescription = "Toggle favorite",
            tint = if (entry.favorite) VaultColors.Amber else VaultColors.Muted
          )
        }
      }
    },
    text = {
      Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          VaultBadge(entry.category.label, VaultColors.EmeraldSoft, VaultColors.Emerald)
          if (isReused) VaultBadge("Reused Password", VaultColors.AmberSoft, VaultColors.Amber)
          if (isWeak) VaultBadge("Weak Password", VaultColors.RoseSoft, VaultColors.Rose)
        }

        if (entry.category == VaultCategory.WIFI) {
          DetailFieldBox("SSID", entry.ssid, isSecret = false, isMono = false, onCopy = { onCopy(entry.ssid, "SSID") })
          DetailFieldBox("Security Type", entry.wifiSecurity.label, isSecret = false, isMono = false, onCopy = { onCopy(entry.wifiSecurity.label, "Security") })
        }
        DetailFieldBox("Username / Email", entry.username, isSecret = false, isMono = false, onCopy = { onCopy(entry.username, "Username") })
        DetailFieldBox("Password", entry.password, isSecret = true, isMono = true, onCopy = { onCopy(entry.password, "Password") })
        if (entry.category == VaultCategory.BANK) {
          DetailFieldBox("Account Number", entry.accountNumber, isSecret = true, isMono = true, onCopy = { onCopy(entry.accountNumber, "Account Number") })
          DetailFieldBox("PIN", entry.pin, isSecret = true, isMono = true, onCopy = { onCopy(entry.pin, "PIN") })
          DetailFieldBox("Card Last 4", entry.cardLast4, isSecret = true, isMono = true, onCopy = { onCopy(entry.cardLast4, "Card Last 4") })
        }
        DetailFieldBox("URL", entry.url, isSecret = false, isMono = false, onCopy = { onCopy(entry.url, "URL") })
        if (entry.notes.isNotEmpty()) {
          DetailFieldBox("Notes", entry.notes, isSecret = false, isMono = false, onCopy = { onCopy(entry.notes, "Notes") })
        }

        val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
        Text(
          "Created: ${fmt.format(Date(entry.createdAt))}\nUpdated: ${fmt.format(Date(entry.updatedAt))}",
          fontSize = 11.sp,
          color = VaultColors.Dim
        )
      }
    },
    confirmButton = {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { confirmDelete = true }) {
          Icon(Icons.Default.Delete, contentDescription = null, tint = VaultColors.Rose, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(4.dp))
          Text("Delete", color = VaultColors.RoseText)
        }
        Button(
          onClick = onEdit,
          colors = ButtonDefaults.buttonColors(containerColor = VaultColors.Emerald, contentColor = VaultColors.OnEmerald)
        ) {
          Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(4.dp))
          Text("Edit", fontWeight = FontWeight.Bold)
        }
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Close", color = VaultColors.Muted) }
    }
  )
}

@Composable
private fun DetailFieldBox(
  label: String,
  value: String,
  isSecret: Boolean,
  isMono: Boolean,
  onCopy: () -> Unit
) {
  if (value.isEmpty()) return
  var revealed by remember { mutableStateOf(!isSecret) }

  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(10.dp))
      .background(VaultColors.Bg)
      .border(1.dp, VaultColors.Border, RoundedCornerShape(10.dp))
      .padding(horizontal = 12.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(label.uppercase(), fontSize = 10.sp, color = VaultColors.Dim, fontWeight = FontWeight.Bold)
      Text(
        text = if (revealed) value else "••••••••••••",
        fontFamily = if (isMono) FontFamily.Monospace else FontFamily.Default,
        fontSize = 14.sp,
        color = VaultColors.Text
      )
    }
    if (isSecret) {
      IconButton(onClick = { revealed = !revealed }) {
        Icon(
          imageVector = if (revealed) Icons.Default.VisibilityOff else Icons.Default.Visibility,
          contentDescription = if (revealed) "Hide $label" else "Reveal $label",
          tint = VaultColors.Muted
        )
      }
    }
    IconButton(onClick = onCopy) {
      Icon(Icons.Default.ContentCopy, contentDescription = "Copy $label", tint = VaultColors.Muted)
    }
  }
}

@Composable
fun EntryFormDialog(
  existingEntry: VaultEntry?,
  viewModel: VaultViewModel,
  generatorSettings: GeneratorSettings,
  onSave: (VaultEntry, isNew: Boolean) -> Unit,
  onDismiss: () -> Unit
) {
  val isEdit = existingEntry != null
  var category by remember { mutableStateOf(existingEntry?.category ?: VaultCategory.SOCIAL_MEDIA) }
  var title by remember { mutableStateOf(existingEntry?.title ?: "") }
  var username by remember { mutableStateOf(existingEntry?.username ?: "") }
  var password by remember { mutableStateOf(existingEntry?.password ?: "") }
  var url by remember { mutableStateOf(existingEntry?.url ?: "") }
  var notes by remember { mutableStateOf(existingEntry?.notes ?: "") }
  var favorite by remember { mutableStateOf(existingEntry?.favorite ?: false) }
  var ssid by remember { mutableStateOf(existingEntry?.ssid ?: "") }
  var wifiSecurity by remember { mutableStateOf(existingEntry?.wifiSecurity ?: WifiSecurity.WPA2) }
  var accountNumber by remember { mutableStateOf(existingEntry?.accountNumber ?: "") }
  var pin by remember { mutableStateOf(existingEntry?.pin ?: "") }
  var cardLast4 by remember { mutableStateOf(existingEntry?.cardLast4 ?: "") }
  var showInlineGenerator by remember { mutableStateOf(false) }
  var formError by remember { mutableStateOf<String?>(null) }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VaultColors.Surface1,
    titleContentColor = VaultColors.Text,
    title = { Text(if (isEdit) "Edit Entry" else "New Vault Entry", fontWeight = FontWeight.Bold) },
    text = {
      Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        Row(
          modifier = Modifier.horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          VaultCategory.entries.forEach { cat ->
            FilterChip(
              selected = category == cat,
              onClick = { category = cat },
              label = { Text(cat.label) },
              leadingIcon = { Icon(categoryIcon(cat), contentDescription = null, modifier = Modifier.size(15.dp)) },
              colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = VaultColors.EmeraldSoft,
                selectedLabelColor = VaultColors.Emerald,
                selectedLeadingIconColor = VaultColors.Emerald,
                containerColor = VaultColors.Surface2,
                labelColor = VaultColors.Muted,
                iconColor = VaultColors.Muted
              )
            )
          }
        }

        OutlinedTextField(
          value = title,
          onValueChange = {
            title = it
            formError = null
          },
          label = { Text("Title *") },
          placeholder = { Text("e.g., Personal Gmail, Chase Checking", color = VaultColors.Dim) },
          singleLine = true,
          colors = vaultFieldColors(),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("entry_title_input")
        )

        if (category == VaultCategory.WIFI) {
          OutlinedTextField(
            value = ssid,
            onValueChange = { ssid = it },
            label = { Text("WiFi SSID") },
            singleLine = true,
            colors = vaultFieldColors(),
            modifier = Modifier.fillMaxWidth()
          )
          Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            WifiSecurity.entries.forEach { sec ->
              FilterChip(
                selected = wifiSecurity == sec,
                onClick = { wifiSecurity = sec },
                label = { Text(sec.label) },
                colors = FilterChipDefaults.filterChipColors(
                  selectedContainerColor = VaultColors.EmeraldSoft,
                  selectedLabelColor = VaultColors.Emerald,
                  containerColor = VaultColors.Surface2,
                  labelColor = VaultColors.Muted
                )
              )
            }
          }
        }

        OutlinedTextField(
          value = username,
          onValueChange = { username = it },
          label = { Text("Username / Email") },
          singleLine = true,
          colors = vaultFieldColors(),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("entry_username_input")
        )

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text("Password", fontSize = 12.sp, color = VaultColors.Muted)
          TextButton(onClick = { showInlineGenerator = !showInlineGenerator }) {
            Text(if (showInlineGenerator) "Hide Generator" else "Generate", color = VaultColors.Emerald, fontWeight = FontWeight.Bold)
          }
        }

        SecretOutlinedField(
          value = password,
          onValueChange = { password = it },
          label = "Password",
          fieldTestTag = "entry_password_input"
        )

        if (showInlineGenerator) {
          Box(
            modifier = Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(10.dp))
              .background(VaultColors.Bg)
              .border(1.dp, VaultColors.Emerald, RoundedCornerShape(10.dp))
              .padding(10.dp)
          ) {
            GeneratorPanel(
              settings = generatorSettings,
              onLengthChange = { viewModel.updateGenerator(length = it) },
              onToggleUpper = { viewModel.updateGenerator(upper = it) },
              onToggleLower = { viewModel.updateGenerator(lower = it) },
              onToggleNumbers = { viewModel.updateGenerator(numbers = it) },
              onToggleSymbols = { viewModel.updateGenerator(symbols = it) },
              onRegenerate = viewModel::regeneratePassword,
              onCopy = { pwd -> viewModel.copySecretWithAutoClear(pwd, "Password") },
              onUsePassword = { pwd ->
                password = pwd
                showInlineGenerator = false
              }
            )
          }
        }

        if (category == VaultCategory.BANK) {
          SecretOutlinedField(value = accountNumber, onValueChange = { accountNumber = it }, label = "Account Number (optional)")
          SecretOutlinedField(value = pin, onValueChange = { pin = it }, label = "PIN (optional)", keyboardType = KeyboardType.NumberPassword)
          SecretOutlinedField(
            value = cardLast4,
            onValueChange = { if (it.length <= 4) cardLast4 = it },
            label = "Card Last 4 (optional)",
            keyboardType = KeyboardType.NumberPassword
          )
        }

        OutlinedTextField(
          value = url,
          onValueChange = { url = it },
          label = { Text("URL") },
          singleLine = true,
          colors = vaultFieldColors(),
          modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
          value = notes,
          onValueChange = { notes = it },
          label = { Text("Notes") },
          minLines = 2,
          maxLines = 4,
          colors = vaultFieldColors(),
          modifier = Modifier.fillMaxWidth()
        )

        Surface(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { favorite = !favorite },
          color = VaultColors.Surface2,
          shape = RoundedCornerShape(10.dp)
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Checkbox(
              checked = favorite,
              onCheckedChange = { favorite = it },
              colors = CheckboxDefaults.colors(checkedColor = VaultColors.Emerald, checkmarkColor = VaultColors.OnEmerald)
            )
            Text("Pin as Favorite", color = VaultColors.Text, fontSize = 13.sp)
          }
        }

        if (formError != null) {
          Text(formError!!, color = VaultColors.RoseText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
      }
    },
    confirmButton = {
      Button(
        onClick = {
          val trimmedTitle = title.trim()
          if (trimmedTitle.isEmpty()) {
            formError = "Title is required."
            return@Button
          }
          val now = System.currentTimeMillis()
          val entry = if (existingEntry != null) {
            existingEntry.copy(
              title = trimmedTitle,
              username = username.trim(),
              password = password,
              url = url.trim(),
              notes = notes,
              category = category,
              favorite = favorite,
              ssid = if (category == VaultCategory.WIFI) ssid.trim() else "",
              wifiSecurity = if (category == VaultCategory.WIFI) wifiSecurity else WifiSecurity.WPA2,
              accountNumber = if (category == VaultCategory.BANK) accountNumber.trim() else "",
              pin = if (category == VaultCategory.BANK) pin.trim() else "",
              cardLast4 = if (category == VaultCategory.BANK) cardLast4.trim() else "",
              updatedAt = now
            )
          } else {
            VaultEntry(
              title = trimmedTitle,
              username = username.trim(),
              password = password,
              url = url.trim(),
              notes = notes,
              category = category,
              favorite = favorite,
              ssid = if (category == VaultCategory.WIFI) ssid.trim() else "",
              wifiSecurity = if (category == VaultCategory.WIFI) wifiSecurity else WifiSecurity.WPA2,
              accountNumber = if (category == VaultCategory.BANK) accountNumber.trim() else "",
              pin = if (category == VaultCategory.BANK) pin.trim() else "",
              cardLast4 = if (category == VaultCategory.BANK) cardLast4.trim() else "",
              createdAt = now,
              updatedAt = now
            )
          }
          onSave(entry, !isEdit)
        },
        colors = ButtonDefaults.buttonColors(containerColor = VaultColors.Emerald, contentColor = VaultColors.OnEmerald),
        modifier = Modifier.testTag("save_entry_button")
      ) {
        Text(if (isEdit) "Save Changes" else "Save Entry", fontWeight = FontWeight.Bold)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel", color = VaultColors.Muted) }
    }
  )
}

@Composable
fun ChangeMasterPasswordDialog(
  onSubmit: (current: String, next: String, onDone: (Boolean, String?) -> Unit) -> Unit,
  onDismiss: () -> Unit
) {
  var current by remember { mutableStateOf("") }
  var next by remember { mutableStateOf("") }
  var confirm by remember { mutableStateOf("") }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }

  AlertDialog(
    onDismissRequest = { if (!busy) onDismiss() },
    containerColor = VaultColors.Surface1,
    titleContentColor = VaultColors.Text,
    title = { Text("Change Master Password", fontWeight = FontWeight.Bold) },
    text = {
      Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        SecretOutlinedField(value = current, onValueChange = { current = it }, label = "Current Master Password")
        SecretOutlinedField(value = next, onValueChange = { next = it }, label = "New Master Password (min 12 chars)")
        StrengthMeterBar(password = next, minHintChars = 12)
        SecretOutlinedField(value = confirm, onValueChange = { confirm = it }, label = "Confirm New Master Password")
        if (error != null) {
          Text(error!!, color = VaultColors.RoseText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
      }
    },
    confirmButton = {
      Button(
        onClick = {
          if (current.isEmpty()) {
            error = "Enter your current master password."
            return@Button
          }
          if (next.length < 12) {
            error = "New password must be at least 12 characters."
            return@Button
          }
          if (next != confirm) {
            error = "New passwords do not match."
            return@Button
          }
          busy = true
          error = null
          onSubmit(current, next) { ok, errMsg ->
            busy = false
            if (ok) onDismiss() else error = errMsg ?: "Failed to update password"
          }
        },
        enabled = !busy,
        colors = ButtonDefaults.buttonColors(containerColor = VaultColors.Emerald, contentColor = VaultColors.OnEmerald)
      ) {
        Text(if (busy) "Re-encrypting..." else "Update", fontWeight = FontWeight.Bold)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel", color = VaultColors.Muted) }
    }
  )
}
