package com.example

import com.example.autofill.NoirAutofillDatasetBuilder
import com.example.vault.VaultCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ExampleUnitTest {
  @Test
  fun bundledOfflinePwaAssetsAreInSync() {
    val projectRoot = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
      .firstOrNull { File(it, "app/src/main/assets/index.html").exists() }
      ?: File(".")
    val rootIndex = File(projectRoot, "index.html")
    val assetIndex = File(projectRoot, "app/src/main/assets/index.html")
    val assetSw = File(projectRoot, "app/src/main/assets/sw.js")
    val assetManifest = File(projectRoot, "app/src/main/assets/manifest.json")

    assertTrue(assetIndex.exists())
    assertTrue(assetSw.exists())
    assertTrue(assetManifest.exists())
    if (rootIndex.exists()) {
      assertEquals(rootIndex.readText(), assetIndex.readText())
    }
    assertTrue(assetIndex.readText().contains("INACTIVITY_LOCK_MS = 120000"))
    assertTrue(assetIndex.readText().contains("APP_VERSION = '2.1.0'"))
    assertTrue(assetIndex.readText().contains("APP_BUILD = '5'"))
    assertTrue(assetIndex.readText().contains("CURRENT_SCHEMA_VERSION = 3"))
    assertTrue(assetSw.readText().contains("const APP_VERSION = '2.1.0';"))
    assertTrue(assetSw.readText().contains("const APP_BUILD = '5';"))
    assertTrue(assetManifest.readText().contains("\"name\": \"NOIR VAULT\""))
    assertTrue(assetManifest.readText().contains("\"version\": \"2.1.0\""))
  }

  @Test
  fun generatorAndStrengthEvaluatorMeetSecurityBaseline() {
    val generated = VaultCrypto.generateSecurePassword(20, upper = true, lower = true, numbers = true, symbols = true)
    assertEquals(20, generated.length)
    val strength = VaultCrypto.evaluatePasswordStrength(generated)
    assertFalse(strength.isWeak)
    assertTrue(strength.bits >= 80)
  }

  @Test
  fun totpGeneratorMatchesRfc6238TestVectors() {
    val base32Secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    assertEquals("287082", NoirAutofillDatasetBuilder.generateTotpCode(base32Secret, 59_000L))
    assertEquals("081804", NoirAutofillDatasetBuilder.generateTotpCode(base32Secret, 1111111109_000L))
    assertEquals("", NoirAutofillDatasetBuilder.generateTotpCode("   ", 59_000L))
  }
}
