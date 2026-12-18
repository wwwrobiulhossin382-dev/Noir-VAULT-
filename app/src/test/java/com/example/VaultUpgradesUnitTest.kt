package com.example

import com.example.nativebridge.VaultDocumentHelper
import com.example.nativebridge.VaultMediaVaultStore
import com.example.nativebridge.VaultSecurityBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VaultUpgradesUnitTest {

  private fun locateProjectRoot(): File {
    return generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
      .firstOrNull { File(it, "app/src/main/assets/index.html").exists() }
      ?: File(".")
  }

  @Test
  fun securityBridgeProfileIsolationPreservesDefaultAndIsolatesCustom() {
    assertEquals("default", VaultSecurityBridge.sanitizeProfileId(null))
    assertEquals("default", VaultSecurityBridge.sanitizeProfileId(""))
    assertEquals("default", VaultSecurityBridge.sanitizeProfileId("default"))
    assertEquals("work_vault_1", VaultSecurityBridge.sanitizeProfileId("work/vault:1"))

    // Default keeps exact legacy keystore alias & pref keys
    assertEquals("noir_vault_biometric_aes_key_v1", VaultSecurityBridge.bioAliasFor("default"))
    assertEquals("bio_iv", VaultSecurityBridge.bioIvKeyFor("default"))
    assertEquals("bio_ciphertext", VaultSecurityBridge.bioDataKeyFor("default"))

    // Custom profiles stay strictly isolated
    val customAlias = VaultSecurityBridge.bioAliasFor("work")
    val customIv = VaultSecurityBridge.bioIvKeyFor("work")
    val customData = VaultSecurityBridge.bioDataKeyFor("work")
    assertNotEquals(VaultSecurityBridge.bioAliasFor("default"), customAlias)
    assertNotEquals(VaultSecurityBridge.bioIvKeyFor("default"), customIv)
    assertNotEquals(VaultSecurityBridge.bioDataKeyFor("default"), customData)
    assertEquals("noir_vault_biometric_aes_key_work", customAlias)
    assertEquals("bio_iv_work", customIv)
    assertEquals("bio_ciphertext_work", customData)
  }

  @Test
  fun mediaVaultStoreProfileDirsAndAliasesAreIsolated() {
    assertEquals("encrypted_vault_media", VaultMediaVaultStore.mediaDirNameFor("default"))
    assertEquals("noir_vault_media_aes_v1", VaultMediaVaultStore.mediaKeyAliasFor("default"))

    assertEquals("encrypted_vault_media_business", VaultMediaVaultStore.mediaDirNameFor("business"))
    assertEquals("noir_vault_media_aes_business", VaultMediaVaultStore.mediaKeyAliasFor("business"))
    assertNotEquals(
      VaultMediaVaultStore.mediaDirNameFor("business"),
      VaultMediaVaultStore.mediaDirNameFor("personal")
    )
  }

  @Test
  fun documentHelperCropClampingEnforcesValidMinimumBounds() {
    val normal = VaultDocumentHelper.clampCropRect(0.1f, 0.2f, 0.9f, 0.8f)
    assertEquals(4, normal.size)
    assertEquals(0.1f, normal[0], 0.0001f)
    assertEquals(0.2f, normal[1], 0.0001f)
    assertEquals(0.9f, normal[2], 0.0001f)
    assertEquals(0.8f, normal[3], 0.0001f)

    // Out-of-bounds & inverted coordinates clamp cleanly to minimum 10% crop size
    val clamped = VaultDocumentHelper.clampCropRect(-0.5f, 0.95f, 0.0f, 0.5f)
    assertTrue(clamped[0] >= 0f && clamped[0] <= 0.85f)
    assertTrue(clamped[1] >= 0f && clamped[1] <= 0.85f)
    assertTrue(clamped[2] - clamped[0] >= 0.099f)
    assertTrue(clamped[3] - clamped[1] >= 0.099f)
    assertTrue(clamped[2] <= 1.0f && clamped[3] <= 1.0f)
  }

  @Test
  fun upgradedWebAppContainsAllModulesAndOrganizedSettings() {
    val root = locateProjectRoot()
    val html = File(root, "app/src/main/assets/index.html").readText()

    // Core upgraded modules
    val requiredSymbols = listOf(
      "openProfileManagerModal",
      "switchActiveProfile",
      "openLockScreenThemeModal",
      "openGlobalSearchModal",
      "openDuplicateFinderModal",
      "openUniversalStorageModal",
      "openStorageAnalyzerModal",
      "verifySensitiveItemAccess",
      "buildSafeMarkdownDom",
      "openMediaGalleryViewer",
      "openDocumentSmartViewer",
      "sanitizeSafeBookmarkUrl",
      "scrollActivePillIfNeeded",
      "smartMergeImportedVault",
      "syncWidgetFavorites",
      "switch-haptic-feedback"
    )
    requiredSymbols.forEach { sym ->
      assertTrue("Missing upgraded symbol: $sym", html.contains(sym))
    }

    // All 15 organized settings groups
    val expectedGroups = listOf(
      "1. Security & Lock",
      "2. Biometric Authentication",
      "3. Multi-Vault Profiles",
      "4. Password & Privacy Controls",
      "5. Vault Organizer & Gallery",
      "6. Private Notes & Documents",
      "7. Search & File Management",
      "8. Backup & Restore",
      "9. Storage & Performance",
      "10. Sync & Offline Access",
      "11. Sharing & Security Controls",
      "12. Interface & Animations",
      "13. Home Screen & Widgets",
      "14. App Icon & Localization",
      "15. About & App Diagnostics"
    )
    expectedGroups.forEach { group ->
      assertTrue("Missing organized settings section: $group", html.contains(group))
    }
  }

  @Test
  fun androidManifestCompliesWithLeastPrivilegeStoragePolicy() {
    val root = locateProjectRoot()
    val manifest = File(root, "app/src/main/AndroidManifest.xml").readText()
    val forbiddenPermissions = listOf(
      "android.permission.READ_EXTERNAL_STORAGE",
      "android.permission.WRITE_EXTERNAL_STORAGE",
      "android.permission.READ_MEDIA_IMAGES",
      "android.permission.READ_MEDIA_VIDEO",
      "android.permission.MANAGE_EXTERNAL_STORAGE"
    )
    forbiddenPermissions.forEach { perm ->
      assertFalse("Forbidden broad storage permission present: $perm", manifest.contains(perm))
    }
    assertTrue(manifest.contains("android.permission.USE_BIOMETRIC"))
    assertTrue(manifest.contains("DocumentScannerActivity"))
  }
}
