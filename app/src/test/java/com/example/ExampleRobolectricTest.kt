package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `app name matches NOIR VAULT`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("NOIR VAULT", appName)
  }

  @Test
  fun `bundled offline PWA assets exist in apk assets`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val indexHtml = context.assets.open("index.html").bufferedReader().use { it.readText() }
    val swJs = context.assets.open("sw.js").bufferedReader().use { it.readText() }
    val manifestJson = context.assets.open("manifest.json").bufferedReader().use { it.readText() }

    assertTrue(indexHtml.contains("NOIR VAULT"))
    assertTrue(indexHtml.contains("local_vault_encrypted_v1"))
    assertTrue(indexHtml.contains("INACTIVITY_LOCK_MS = 120000"))
    assertTrue(indexHtml.contains("CURRENT_SCHEMA_VERSION = 3"))
    assertTrue(swJs.contains("const APP_VERSION = '2.1.0';"))
    assertTrue(swJs.contains("const APP_BUILD = '5';"))
    assertTrue(manifestJson.contains("\"name\": \"NOIR VAULT\""))
  }
}
