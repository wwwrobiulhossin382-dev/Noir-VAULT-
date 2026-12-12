package com.example.vault

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.crypto.spec.SecretKeySpec

enum class VaultScreen {
  SETUP,
  UNLOCK,
  CORRUPT,
  UNLOCKED
}

enum class MainTab(val label: String) {
  VAULT("Vault"),
  GENERATOR("Generator"),
  SETTINGS("Settings")
}

data class GeneratorSettings(
  val length: Int = 20,
  val upper: Boolean = true,
  val lower: Boolean = true,
  val numbers: Boolean = true,
  val symbols: Boolean = true,
  val currentPassword: String = VaultCrypto.generateSecurePassword(20, true, true, true, true)
)

data class VaultUiState(
  val screen: VaultScreen = VaultScreen.SETUP,
  val activeTab: MainTab = MainTab.VAULT,
  val isBusy: Boolean = false,
  val authError: String? = null,
  val noticeMessage: String? = null,
  val corruptReason: String? = null,
  val lockoutSecondsRemaining: Int = 0,
  val entries: List<VaultEntry> = emptyList(),
  val searchQuery: String = "",
  val filterCategory: VaultCategory? = null,
  val sortBy: VaultSort = VaultSort.FAVORITES,
  val changesSinceBackup: Int = 0,
  val backupBannerDismissed: Boolean = false,
  val reusedPasswords: Set<String> = emptySet(),
  val generator: GeneratorSettings = GeneratorSettings(),
  val toastMessage: String? = null,
  val pendingImportEnvelope: EncryptedEnvelope? = null,
  val pendingImportLockedRestore: Boolean = false,
  val pendingImportDecrypted: VaultData? = null,
  val pendingImportError: String? = null
)

class VaultViewModel(application: Application) : AndroidViewModel(application) {
  private val storage = VaultStorage(application)

  // Sensitive secrets held ONLY in memory while unlocked
  private var activeKey: SecretKeySpec? = null
  private var activeSaltB64: String? = null
  private var activeIterations: Int = KDF_ITERATIONS
  private var activeVaultData: VaultData? = null

  private var failedAttempts: Int = 0
  private var lockoutUntilMs: Long = 0L
  private var backgroundedAtMs: Long? = null

  private var inactivityJob: Job? = null
  private var backgroundLockJob: Job? = null
  private var lockoutTickerJob: Job? = null
  private var clipboardJob: Job? = null
  private var toastDismissJob: Job? = null

  private val _uiState = MutableStateFlow(VaultUiState())
  val uiState: StateFlow<VaultUiState> = _uiState.asStateFlow()

  init {
    refreshInitialRoute()
  }

  private fun refreshInitialRoute(notice: String? = null) {
    if (!storage.hasVault()) {
      _uiState.update {
        it.copy(
          screen = VaultScreen.SETUP,
          authError = null,
          noticeMessage = notice,
          corruptReason = null
        )
      }
      return
    }
    try {
      storage.loadEnvelope()
      _uiState.update {
        it.copy(
          screen = VaultScreen.UNLOCK,
          authError = null,
          noticeMessage = notice,
          corruptReason = null
        )
      }
    } catch (e: Exception) {
      _uiState.update {
        it.copy(
          screen = VaultScreen.CORRUPT,
          corruptReason = e.message ?: "CORRUPT_DATA",
          noticeMessage = null
        )
      }
    }
  }

  fun recordUserActivity() {
    if (_uiState.value.screen != VaultScreen.UNLOCKED) return
    inactivityJob?.cancel()
    inactivityJob = viewModelScope.launch {
      delay(INACTIVITY_TIMEOUT_MS)
      if (_uiState.value.screen == VaultScreen.UNLOCKED) {
        lockVault("Auto-locked after 2 minutes of inactivity.")
      }
    }
  }

  fun onAppBackgrounded() {
    if (_uiState.value.screen != VaultScreen.UNLOCKED) return
    backgroundedAtMs = SystemClock.elapsedRealtime()
    backgroundLockJob?.cancel()
    backgroundLockJob = viewModelScope.launch {
      delay(HIDDEN_LOCK_MS)
      if (_uiState.value.screen == VaultScreen.UNLOCKED) {
        lockVault("Auto-locked after 30s in background.")
      }
    }
  }

  fun onAppForegrounded() {
    backgroundLockJob?.cancel()
    backgroundLockJob = null
    val bgTime = backgroundedAtMs
    backgroundedAtMs = null
    if (_uiState.value.screen == VaultScreen.UNLOCKED && bgTime != null) {
      if (SystemClock.elapsedRealtime() - bgTime >= HIDDEN_LOCK_MS) {
        lockVault("Auto-locked after 30+ seconds in background.")
      } else {
        recordUserActivity()
      }
    }
  }

  fun lockVault(notice: String? = null) {
    inactivityJob?.cancel()
    inactivityJob = null
    backgroundLockJob?.cancel()
    backgroundLockJob = null
    backgroundedAtMs = null

    activeKey = null
    activeSaltB64 = null
    activeVaultData = null

    _uiState.update { state ->
      state.copy(
        entries = emptyList(),
        searchQuery = "",
        filterCategory = null,
        changesSinceBackup = 0,
        reusedPasswords = emptySet(),
        pendingImportEnvelope = null,
        pendingImportDecrypted = null,
        pendingImportError = null,
        generator = state.generator.copy(currentPassword = "")
      )
    }
    refreshInitialRoute(notice)
  }

  fun createVault(masterPassword: String, onError: (String) -> Unit) {
    if (masterPassword.length < 12) {
      onError("Master password must be at least 12 characters.")
      return
    }
    _uiState.update { it.copy(isBusy = true, authError = null) }
    val pwdChars = masterPassword.toCharArray()
    viewModelScope.launch {
      try {
        val result = withContext(Dispatchers.Default) {
          val salt = VaultCrypto.randomBytes(VaultCrypto.SALT_BYTES)
          val saltB64 = VaultCrypto.toBase64(salt)
          val key = VaultCrypto.deriveAesKey(pwdChars, salt, KDF_ITERATIONS)
          val initialData = VaultData(version = CURRENT_SCHEMA_VERSION, changesSinceBackup = 0, entries = emptyList())
          val json = VaultSerializer.vaultDataToJson(initialData)
          val (ivB64, cipherB64) = VaultCrypto.encrypt(key, json)
          val env = EncryptedEnvelope(
            version = CURRENT_SCHEMA_VERSION,
            kdf = KdfParams(KDF_NAME, KDF_HASH, KDF_ITERATIONS),
            salt = saltB64,
            iv = ivB64,
            ciphertext = cipherB64
          )
          val saved = storage.saveEnvelope(env)
          Triple(saved, key, saltB64) to initialData
        }
        val (triple, initialData) = result
        val (savedOk, key, saltB64) = triple
        if (!savedOk) {
          _uiState.update { it.copy(isBusy = false) }
          onError("Could not write encrypted vault to storage.")
          return@launch
        }
        activeKey = key
        activeSaltB64 = saltB64
        activeIterations = KDF_ITERATIONS
        activeVaultData = initialData
        failedAttempts = 0
        lockoutUntilMs = 0L

        _uiState.update {
          it.copy(
            screen = VaultScreen.UNLOCKED,
            activeTab = MainTab.VAULT,
            isBusy = false,
            authError = null,
            noticeMessage = null,
            entries = emptyList(),
            changesSinceBackup = 0,
            reusedPasswords = emptySet(),
            generator = GeneratorSettings()
          )
        }
        recordUserActivity()
        showToast("Vault created & encrypted locally", 2500L)
      } catch (e: Exception) {
        _uiState.update { it.copy(isBusy = false) }
        onError("Failed to create vault.")
      } finally {
        pwdChars.fill('\u0000')
      }
    }
  }

  fun unlockVault(masterPassword: String) {
    val now = SystemClock.elapsedRealtime()
    if (now < lockoutUntilMs) {
      startLockoutTicker()
      return
    }
    if (masterPassword.isEmpty()) {
      _uiState.update { it.copy(authError = "Incorrect password") }
      return
    }

    _uiState.update { it.copy(isBusy = true, authError = null) }
    val pwdChars = masterPassword.toCharArray()
    viewModelScope.launch {
      try {
        val unlocked = withContext(Dispatchers.Default) {
          val env = storage.loadEnvelope() ?: throw IllegalStateException("NO_VAULT")
          val saltBytes = VaultCrypto.fromBase64(env.salt)
          val key = VaultCrypto.deriveAesKey(pwdChars, saltBytes, env.kdf.iterations)
          val plainJson = VaultCrypto.decrypt(key, env.iv, env.ciphertext)
          val data = VaultSerializer.migrate(plainJson, env.version)
          Triple(key, env, data)
        }
        val (key, env, data) = unlocked
        activeKey = key
        activeSaltB64 = env.salt
        activeIterations = env.kdf.iterations
        activeVaultData = data
        failedAttempts = 0
        lockoutUntilMs = 0L

        _uiState.update {
          it.copy(
            screen = VaultScreen.UNLOCKED,
            activeTab = MainTab.VAULT,
            isBusy = false,
            authError = null,
            noticeMessage = null,
            entries = data.entries,
            changesSinceBackup = data.changesSinceBackup,
            reusedPasswords = computeReusedPasswords(data.entries),
            generator = GeneratorSettings()
          )
        }
        recordUserActivity()
      } catch (_: Exception) {
        failedAttempts += 1
        if (failedAttempts >= 5) {
          val delayIdx = minOf(failedAttempts - 5, LOCKOUT_DELAYS_SEC.lastIndex)
          val delaySec = LOCKOUT_DELAYS_SEC[delayIdx]
          lockoutUntilMs = SystemClock.elapsedRealtime() + delaySec * 1000L
          _uiState.update {
            it.copy(
              isBusy = false,
              authError = "Incorrect password",
              lockoutSecondsRemaining = delaySec
            )
          }
          startLockoutTicker()
        } else {
          _uiState.update {
            it.copy(isBusy = false, authError = "Incorrect password")
          }
        }
      } finally {
        pwdChars.fill('\u0000')
      }
    }
  }

  private fun startLockoutTicker() {
    lockoutTickerJob?.cancel()
    lockoutTickerJob = viewModelScope.launch {
      while (true) {
        val remMs = lockoutUntilMs - SystemClock.elapsedRealtime()
        if (remMs <= 0L) {
          _uiState.update { it.copy(lockoutSecondsRemaining = 0) }
          break
        }
        val secs = ((remMs + 999L) / 1000L).toInt()
        _uiState.update { it.copy(lockoutSecondsRemaining = secs) }
        delay(300L)
      }
    }
  }

  fun selectTab(tab: MainTab) {
    recordUserActivity()
    _uiState.update { state ->
      val gen = if (tab == MainTab.GENERATOR && state.generator.currentPassword.isEmpty()) {
        state.generator.copy(
          currentPassword = VaultCrypto.generateSecurePassword(
            state.generator.length,
            state.generator.upper,
            state.generator.lower,
            state.generator.numbers,
            state.generator.symbols
          )
        )
      } else {
        state.generator
      }
      state.copy(activeTab = tab, generator = gen)
    }
  }

  fun setSearchQuery(query: String) {
    recordUserActivity()
    _uiState.update { it.copy(searchQuery = query) }
  }

  fun setCategoryFilter(category: VaultCategory?) {
    recordUserActivity()
    _uiState.update { it.copy(filterCategory = category) }
  }

  fun setSort(sort: VaultSort) {
    recordUserActivity()
    _uiState.update { it.copy(sortBy = sort) }
  }

  fun dismissBackupBanner() {
    recordUserActivity()
    _uiState.update { it.copy(backupBannerDismissed = true) }
  }

  fun upsertEntry(entry: VaultEntry, isNew: Boolean) {
    recordUserActivity()
    val current = activeVaultData ?: return
    val updatedList = if (isNew) {
      listOf(entry) + current.entries
    } else {
      current.entries.map { if (it.id == entry.id) entry else it }
    }
    val nextData = current.copy(
      changesSinceBackup = current.changesSinceBackup + 1,
      entries = updatedList
    )
    persistVaultData(nextData, if (isNew) "Entry saved" else "Entry updated")
  }

  fun toggleFavorite(entryId: String) {
    recordUserActivity()
    val current = activeVaultData ?: return
    val updatedList = current.entries.map {
      if (it.id == entryId) it.copy(favorite = !it.favorite, updatedAt = System.currentTimeMillis()) else it
    }
    val nextData = current.copy(
      changesSinceBackup = current.changesSinceBackup + 1,
      entries = updatedList
    )
    persistVaultData(nextData, null)
  }

  fun deleteEntry(entryId: String) {
    recordUserActivity()
    val current = activeVaultData ?: return
    val updatedList = current.entries.filterNot { it.id == entryId }
    val nextData = current.copy(
      changesSinceBackup = current.changesSinceBackup + 1,
      entries = updatedList
    )
    persistVaultData(nextData, "Entry deleted")
  }

  private fun persistVaultData(nextData: VaultData, toastOnSuccess: String?) {
    val key = activeKey ?: return
    val saltB64 = activeSaltB64 ?: return
    val iterations = activeIterations
    viewModelScope.launch {
      val saved = withContext(Dispatchers.Default) {
        val json = VaultSerializer.vaultDataToJson(nextData)
        val (ivB64, cipherB64) = VaultCrypto.encrypt(key, json)
        val env = EncryptedEnvelope(
          version = CURRENT_SCHEMA_VERSION,
          kdf = KdfParams(KDF_NAME, KDF_HASH, iterations),
          salt = saltB64,
          iv = ivB64,
          ciphertext = cipherB64
        )
        storage.saveEnvelope(env)
      }
      if (saved) {
        activeVaultData = nextData
        _uiState.update {
          it.copy(
            entries = nextData.entries,
            changesSinceBackup = nextData.changesSinceBackup,
            reusedPasswords = computeReusedPasswords(nextData.entries)
          )
        }
        if (toastOnSuccess != null) showToast(toastOnSuccess, 2200L)
      } else {
        showToast("Storage full! Could not save.", 3000L)
      }
    }
  }

  private fun computeReusedPasswords(entries: List<VaultEntry>): Set<String> {
    val counts = HashMap<String, Int>()
    for (entry in entries) {
      if (entry.password.isEmpty()) continue
      counts[entry.password] = (counts[entry.password] ?: 0) + 1
    }
    return counts.filterValues { it > 1 }.keys
  }

  fun updateGenerator(
    length: Int? = null,
    upper: Boolean? = null,
    lower: Boolean? = null,
    numbers: Boolean? = null,
    symbols: Boolean? = null
  ) {
    recordUserActivity()
    _uiState.update { state ->
      val g = state.generator
      val nextLen = (length ?: g.length).coerceIn(8, 64)
      val nextUpper = upper ?: g.upper
      val nextLower = lower ?: g.lower
      val nextNum = numbers ?: g.numbers
      val nextSym = symbols ?: g.symbols
      if (!nextUpper && !nextLower && !nextNum && !nextSym) {
        return@update state
      }
      val pwd = VaultCrypto.generateSecurePassword(nextLen, nextUpper, nextLower, nextNum, nextSym)
      state.copy(
        generator = GeneratorSettings(
          length = nextLen,
          upper = nextUpper,
          lower = nextLower,
          numbers = nextNum,
          symbols = nextSym,
          currentPassword = pwd
        )
      )
    }
  }

  fun regeneratePassword() {
    updateGenerator()
  }

  fun changeMasterPassword(
    currentPassword: String,
    newPassword: String,
    onResult: (success: Boolean, error: String?) -> Unit
  ) {
    recordUserActivity()
    if (newPassword.length < 12) {
      onResult(false, "New password must be at least 12 characters.")
      return
    }
    val data = activeVaultData ?: return
    val curChars = currentPassword.toCharArray()
    val newChars = newPassword.toCharArray()

    viewModelScope.launch {
      try {
        val result = withContext(Dispatchers.Default) {
          val env = storage.loadEnvelope() ?: throw IllegalStateException("NO_VAULT")
          val oldKey = VaultCrypto.deriveAesKey(curChars, VaultCrypto.fromBase64(env.salt), env.kdf.iterations)
          VaultCrypto.decrypt(oldKey, env.iv, env.ciphertext)

          val newSalt = VaultCrypto.randomBytes(VaultCrypto.SALT_BYTES)
          val newSaltB64 = VaultCrypto.toBase64(newSalt)
          val newKey = VaultCrypto.deriveAesKey(newChars, newSalt, KDF_ITERATIONS)
          val json = VaultSerializer.vaultDataToJson(data)
          val (ivB64, cipherB64) = VaultCrypto.encrypt(newKey, json)
          val updatedEnv = EncryptedEnvelope(
            version = CURRENT_SCHEMA_VERSION,
            kdf = KdfParams(KDF_NAME, KDF_HASH, KDF_ITERATIONS),
            salt = newSaltB64,
            iv = ivB64,
            ciphertext = cipherB64
          )
          val ok = storage.saveEnvelope(updatedEnv)
          if (!ok) throw IllegalStateException("SAVE_FAILED")
          newKey to newSaltB64
        }
        activeKey = result.first
        activeSaltB64 = result.second
        activeIterations = KDF_ITERATIONS
        onResult(true, null)
        showToast("Master password updated & vault re-encrypted", 2600L)
      } catch (_: Exception) {
        onResult(false, "Incorrect current password")
      } finally {
        curChars.fill('\u0000')
        newChars.fill('\u0000')
      }
    }
  }

  suspend fun prepareEncryptedExportJson(): Pair<String, String>? {
    recordUserActivity()
    val key = activeKey ?: return null
    val saltB64 = activeSaltB64 ?: return null
    val data = activeVaultData ?: return null
    val resetData = data.copy(changesSinceBackup = 0)
    return withContext(Dispatchers.Default) {
      val json = VaultSerializer.vaultDataToJson(resetData)
      val (ivB64, cipherB64) = VaultCrypto.encrypt(key, json)
      val env = EncryptedEnvelope(
        version = CURRENT_SCHEMA_VERSION,
        kdf = KdfParams(KDF_NAME, KDF_HASH, activeIterations),
        salt = saltB64,
        iv = ivB64,
        ciphertext = cipherB64
      )
      if (!storage.saveEnvelope(env)) return@withContext null
      activeVaultData = resetData
      storage.buildBackupFilename() to VaultSerializer.envelopeToJson(env, pretty = true)
    }?.also {
      _uiState.update { it.copy(changesSinceBackup = 0, backupBannerDismissed = false) }
    }
  }

  fun handleImportedRawJson(rawJson: String, isLockedRestore: Boolean) {
    try {
      val envelope = VaultCrypto.validateEnvelopeJson(rawJson)
      _uiState.update {
        it.copy(
          pendingImportEnvelope = envelope,
          pendingImportLockedRestore = isLockedRestore,
          pendingImportDecrypted = null,
          pendingImportError = null
        )
      }
    } catch (_: Exception) {
      showToast("Invalid or corrupt backup file format", 3000L)
    }
  }

  fun decryptPendingImport(backupPassword: String) {
    val env = _uiState.value.pendingImportEnvelope ?: return
    val lockedRestore = _uiState.value.pendingImportLockedRestore
    val pwdChars = backupPassword.toCharArray()
    _uiState.update { it.copy(isBusy = true, pendingImportError = null) }

    viewModelScope.launch {
      try {
        val decrypted = withContext(Dispatchers.Default) {
          val backupKey = VaultCrypto.deriveAesKey(pwdChars, VaultCrypto.fromBase64(env.salt), env.kdf.iterations)
          val plainJson = VaultCrypto.decrypt(backupKey, env.iv, env.ciphertext)
          val data = VaultSerializer.migrate(plainJson, env.version)
          backupKey to data
        }
        val (backupKey, importedData) = decrypted

        if (lockedRestore) {
          val saved = withContext(Dispatchers.Default) { storage.saveEnvelope(env) }
          if (!saved) {
            _uiState.update { it.copy(isBusy = false, pendingImportError = "Could not save restored vault") }
            return@launch
          }
          activeKey = backupKey
          activeSaltB64 = env.salt
          activeIterations = env.kdf.iterations
          activeVaultData = importedData
          failedAttempts = 0
          lockoutUntilMs = 0L
          _uiState.update {
            it.copy(
              screen = VaultScreen.UNLOCKED,
              activeTab = MainTab.VAULT,
              isBusy = false,
              entries = importedData.entries,
              changesSinceBackup = importedData.changesSinceBackup,
              reusedPasswords = computeReusedPasswords(importedData.entries),
              pendingImportEnvelope = null,
              pendingImportDecrypted = null,
              pendingImportError = null,
              generator = GeneratorSettings()
            )
          }
          recordUserActivity()
          showToast("Restored ${importedData.entries.size} entries", 2600L)
        } else {
          _uiState.update {
            it.copy(isBusy = false, pendingImportDecrypted = importedData, pendingImportError = null)
          }
        }
      } catch (_: Exception) {
        _uiState.update { it.copy(isBusy = false, pendingImportError = "Incorrect password") }
      } finally {
        pwdChars.fill('\u0000')
      }
    }
  }

  fun applyImportedEntries(replaceAll: Boolean) {
    recordUserActivity()
    val imported = _uiState.value.pendingImportDecrypted ?: return
    val current = activeVaultData ?: return

    val nextData = if (replaceAll) {
      current.copy(changesSinceBackup = 0, entries = imported.entries)
    } else {
      val merged = current.entries.toMutableList()
      val existingById = current.entries.associateBy { it.id }.toMutableMap()
      for (imp in imported.entries) {
        val match = existingById[imp.id]
        if (match != null) {
          val identical = match.title == imp.title &&
            match.username == imp.username &&
            match.password == imp.password &&
            match.updatedAt == imp.updatedAt
          if (identical) continue
          val reId = imp.copy(id = UUID.randomUUID().toString())
          merged.add(reId)
          existingById[reId.id] = reId
        } else {
          merged.add(imp)
          existingById[imp.id] = imp
        }
      }
      current.copy(changesSinceBackup = current.changesSinceBackup + 1, entries = merged)
    }

    _uiState.update {
      it.copy(pendingImportEnvelope = null, pendingImportDecrypted = null, pendingImportError = null)
    }
    val msg = if (replaceAll) "Replaced vault with ${imported.entries.size} entries" else "Backup merged"
    persistVaultData(nextData, msg)
  }

  fun cancelImport() {
    _uiState.update {
      it.copy(pendingImportEnvelope = null, pendingImportDecrypted = null, pendingImportError = null)
    }
  }

  fun wipeAllData() {
    storage.wipe()
    lockVault(null)
    showToast("All local vault data wiped", 2600L)
  }

  fun copySecretWithAutoClear(secret: String, label: String) {
    recordUserActivity()
    if (secret.isEmpty()) {
      showToast("Nothing to copy", 2000L)
      return
    }
    writeToClipboard(secret, sensitive = true)
    clipboardJob?.cancel()
    toastDismissJob?.cancel()
    clipboardJob = viewModelScope.launch {
      for (sec in CLIPBOARD_CLEAR_SECONDS downTo 1) {
        _uiState.update { it.copy(toastMessage = "$label copied • Clearing in ${sec}s") }
        delay(1000L)
      }
      writeToClipboard("", sensitive = false)
      showToast("Clipboard cleared", 2200L)
    }
  }

  fun showToast(message: String, durationMs: Long = 2400L) {
    toastDismissJob?.cancel()
    _uiState.update { it.copy(toastMessage = message) }
    if (durationMs > 0L) {
      toastDismissJob = viewModelScope.launch {
        delay(durationMs)
        _uiState.update { it.copy(toastMessage = null) }
      }
    }
  }

  private fun writeToClipboard(text: String, sensitive: Boolean) {
    val cm = getApplication<Application>().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    val clip = ClipData.newPlainText("vault_secret", text)
    if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      clip.description.extras = PersistableBundle().apply {
        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
      }
    }
    cm.setPrimaryClip(clip)
  }

  companion object {
    private const val INACTIVITY_TIMEOUT_MS = 2 * 60 * 1000L
    private const val HIDDEN_LOCK_MS = 30 * 1000L
    private const val CLIPBOARD_CLEAR_SECONDS = 20
    private val LOCKOUT_DELAYS_SEC = listOf(5, 15, 60)
  }
}
