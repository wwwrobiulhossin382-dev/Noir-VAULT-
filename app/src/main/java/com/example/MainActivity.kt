package com.example

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.ChangeMasterPasswordDialog
import com.example.ui.CorruptVaultScreen
import com.example.ui.DoubleWipeDialog
import com.example.ui.EntryDetailDialog
import com.example.ui.EntryFormDialog
import com.example.ui.ImportBackupDialogs
import com.example.ui.SetupVaultScreen
import com.example.ui.UnlockVaultScreen
import com.example.ui.VaultColors
import com.example.ui.VaultUnlockedTabContent
import com.example.ui.theme.MyApplicationTheme
import com.example.vault.MainTab
import com.example.vault.VaultEntry
import com.example.vault.VaultScreen
import com.example.vault.VaultViewModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
  private val viewModel: VaultViewModel by viewModels()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
    )
    setContent {
      MyApplicationTheme(darkTheme = true, dynamicColor = false) {
        VaultRootScreen(viewModel = viewModel)
      }
    }
  }
}

@Composable
private fun VaultRootScreen(viewModel: VaultViewModel) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val scope = rememberCoroutineScope()

  var selectedEntry by remember { mutableStateOf<VaultEntry?>(null) }
  var editingEntry by remember { mutableStateOf<VaultEntry?>(null) }
  var showNewEntryForm by remember { mutableStateOf(false) }
  var showChangeMaster by remember { mutableStateOf(false) }
  var showWipeDialog by remember { mutableStateOf(false) }
  var pendingImportLockedRestore by remember { mutableStateOf(false) }
  var pendingExportJson by remember { mutableStateOf<String?>(null) }

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_STOP -> viewModel.onAppBackgrounded()
        Lifecycle.Event.ON_START -> viewModel.onAppForegrounded()
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  // Clear modal states whenever vault locks
  if (state.screen != VaultScreen.UNLOCKED) {
    selectedEntry = null
    editingEntry = null
    showNewEntryForm = false
    showChangeMaster = false
  }

  val openDocumentLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument()
  ) { uri ->
    if (uri != null) {
      try {
        val raw = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        if (raw != null) {
          viewModel.handleImportedRawJson(raw, pendingImportLockedRestore)
        } else {
          viewModel.showToast("Failed to read backup file")
        }
      } catch (_: Exception) {
        viewModel.showToast("Failed to read backup file")
      }
    }
  }

  val createDocumentLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("application/json")
  ) { uri ->
    val content = pendingExportJson
    pendingExportJson = null
    if (uri != null && content != null) {
      try {
        context.contentResolver.openOutputStream(uri)?.use { out ->
          out.write(content.toByteArray(Charsets.UTF_8))
        }
        viewModel.showToast("Encrypted backup exported", 2600L)
      } catch (_: Exception) {
        viewModel.showToast("Could not write backup file")
      }
    }
  }

  val launchImport: (Boolean) -> Unit = { lockedRestore ->
    pendingImportLockedRestore = lockedRestore
    openDocumentLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
  }

  val launchExport: () -> Unit = {
    scope.launch {
      val prepared = viewModel.prepareEncryptedExportJson()
      if (prepared != null) {
        pendingExportJson = prepared.second
        createDocumentLauncher.launch(prepared.first)
      } else {
        viewModel.showToast("Could not export encrypted backup")
      }
    }
  }

  BackHandler(enabled = state.screen == VaultScreen.UNLOCKED && state.activeTab != MainTab.VAULT) {
    viewModel.selectTab(MainTab.VAULT)
  }

  Scaffold(
    modifier = Modifier
      .fillMaxSize()
      .pointerInput(state.screen) {
        if (state.screen == VaultScreen.UNLOCKED) {
          awaitPointerEventScope {
            while (true) {
              awaitPointerEvent(PointerEventPass.Initial)
              viewModel.recordUserActivity()
            }
          }
        }
      },
    containerColor = VaultColors.Bg,
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
    topBar = {
      VaultTopBar(
        isUnlocked = state.screen == VaultScreen.UNLOCKED,
        onManualLock = { viewModel.lockVault("Vault locked manually.") }
      )
    },
    bottomBar = {
      if (state.screen == VaultScreen.UNLOCKED) {
        NavigationBar(
          containerColor = VaultColors.Surface1,
          windowInsets = WindowInsets.navigationBars
        ) {
          MainTab.entries.forEach { tab ->
            val active = state.activeTab == tab
            val icon = when (tab) {
              MainTab.VAULT -> if (active) Icons.Filled.Lock else Icons.Outlined.Lock
              MainTab.GENERATOR -> if (active) Icons.Filled.Key else Icons.Outlined.Key
              MainTab.SETTINGS -> if (active) Icons.Filled.Settings else Icons.Outlined.Settings
            }
            NavigationBarItem(
              selected = active,
              onClick = { viewModel.selectTab(tab) },
              icon = { Icon(icon, contentDescription = tab.label) },
              label = { Text(tab.label, fontWeight = FontWeight.SemiBold) },
              colors = NavigationBarItemDefaults.colors(
                selectedIconColor = VaultColors.Emerald,
                selectedTextColor = VaultColors.Emerald,
                indicatorColor = VaultColors.EmeraldSoft,
                unselectedIconColor = VaultColors.Muted,
                unselectedTextColor = VaultColors.Muted
              ),
              modifier = Modifier.testTag("nav_${tab.name.lowercase()}")
            )
          }
        }
      }
    },
    floatingActionButton = {
      if (state.screen == VaultScreen.UNLOCKED && state.activeTab == MainTab.VAULT) {
        FloatingActionButton(
          onClick = {
            viewModel.recordUserActivity()
            showNewEntryForm = true
          },
          containerColor = VaultColors.Emerald,
          contentColor = VaultColors.OnEmerald,
          shape = RoundedCornerShape(16.dp),
          modifier = Modifier.testTag("fab_add_entry")
        ) {
          Icon(Icons.Default.Add, contentDescription = "Add new entry")
        }
      }
    }
  ) { innerPadding ->
    Box(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .let { m ->
          if (state.screen != VaultScreen.UNLOCKED) m.windowInsetsPadding(WindowInsets.navigationBars) else m
        }
    ) {
      when (state.screen) {
        VaultScreen.SETUP -> SetupVaultScreen(
          isBusy = state.isBusy,
          onCreateVault = { pwd, onErr -> viewModel.createVault(pwd, onErr) },
          onRestoreBackup = { launchImport(true) }
        )
        VaultScreen.UNLOCK -> UnlockVaultScreen(
          isBusy = state.isBusy,
          authError = state.authError,
          noticeMessage = state.noticeMessage,
          lockoutSecondsRemaining = state.lockoutSecondsRemaining,
          onUnlock = viewModel::unlockVault,
          onRestoreBackup = { launchImport(true) },
          onWipeRequested = { showWipeDialog = true }
        )
        VaultScreen.CORRUPT -> CorruptVaultScreen(
          reason = state.corruptReason ?: "CORRUPT",
          onRestoreBackup = { launchImport(true) },
          onWipeRequested = { showWipeDialog = true }
        )
        VaultScreen.UNLOCKED -> VaultUnlockedTabContent(
          state = state,
          viewModel = viewModel,
          onSelectEntry = {
            viewModel.recordUserActivity()
            selectedEntry = it
          },
          onAddEntry = {
            viewModel.recordUserActivity()
            showNewEntryForm = true
          },
          onExportBackup = launchExport,
          onImportBackup = { launchImport(false) },
          onOpenChangeMaster = {
            viewModel.recordUserActivity()
            showChangeMaster = true
          },
          onOpenWipeDialog = {
            viewModel.recordUserActivity()
            showWipeDialog = true
          }
        )
      }

      if (state.toastMessage != null) {
        Box(
          modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(bottom = 18.dp, start = 16.dp, end = 16.dp)
            .clip(CircleShape)
            .background(VaultColors.Surface3)
            .border(1.dp, VaultColors.Border, CircleShape)
            .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
          Text(
            text = state.toastMessage!!,
            color = VaultColors.Text,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
          )
        }
      }
    }
  }

  val activeSelected = selectedEntry?.let { sel -> state.entries.firstOrNull { it.id == sel.id } }
  if (activeSelected != null && editingEntry == null) {
    val isReused = activeSelected.password.isNotEmpty() && state.reusedPasswords.contains(activeSelected.password)
    EntryDetailDialog(
      entry = activeSelected,
      isReused = isReused,
      onToggleFavorite = { viewModel.toggleFavorite(activeSelected.id) },
      onCopy = viewModel::copySecretWithAutoClear,
      onEdit = {
        editingEntry = activeSelected
        selectedEntry = null
      },
      onDelete = {
        viewModel.deleteEntry(activeSelected.id)
        selectedEntry = null
      },
      onDismiss = { selectedEntry = null }
    )
  }

  if (showNewEntryForm || editingEntry != null) {
    EntryFormDialog(
      existingEntry = editingEntry,
      viewModel = viewModel,
      generatorSettings = state.generator,
      onSave = { entry, isNew ->
        viewModel.upsertEntry(entry, isNew)
        showNewEntryForm = false
        editingEntry = null
      },
      onDismiss = {
        showNewEntryForm = false
        editingEntry = null
      }
    )
  }

  if (showChangeMaster) {
    ChangeMasterPasswordDialog(
      onSubmit = viewModel::changeMasterPassword,
      onDismiss = { showChangeMaster = false }
    )
  }

  if (showWipeDialog) {
    DoubleWipeDialog(
      onDismiss = { showWipeDialog = false },
      onConfirmWipe = {
        showWipeDialog = false
        viewModel.wipeAllData()
      }
    )
  }

  ImportBackupDialogs(
    envelope = state.pendingImportEnvelope,
    decryptedData = state.pendingImportDecrypted,
    error = state.pendingImportError,
    isBusy = state.isBusy,
    onDecrypt = viewModel::decryptPendingImport,
    onApply = viewModel::applyImportedEntries,
    onCancel = viewModel::cancelImport
  )
}

@Composable
private fun VaultTopBar(
  isUnlocked: Boolean,
  onManualLock: () -> Unit
) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .background(VaultColors.Bg)
      .windowInsetsPadding(WindowInsets.statusBars)
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        Box(
          modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(VaultColors.EmeraldSoft)
            .border(1.dp, Color(0x5910B981), RoundedCornerShape(10.dp)),
          contentAlignment = Alignment.Center
        ) {
          Icon(
            imageVector = Icons.Default.Shield,
            contentDescription = "Local Vault",
            tint = VaultColors.Emerald,
            modifier = Modifier.size(20.dp)
          )
        }
        Column {
          Text("Local Vault", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = VaultColors.Text)
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
          ) {
            Box(
              modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(VaultColors.Emerald)
            )
            Text(
              "Offline • Encrypted locally",
              fontSize = 11.sp,
              fontWeight = FontWeight.SemiBold,
              color = VaultColors.Emerald
            )
          }
        }
      }

      if (isUnlocked) {
        OutlinedButton(
          onClick = onManualLock,
          shape = RoundedCornerShape(10.dp),
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
          modifier = Modifier.testTag("manual_lock_button")
        ) {
          Icon(Icons.Default.Lock, contentDescription = null, tint = VaultColors.Text, modifier = Modifier.size(15.dp))
          Spacer(Modifier.width(6.dp))
          Text("Lock", color = VaultColors.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
      }
    }
    HorizontalDivider(color = VaultColors.Border)
  }
}
