package com.example

import android.content.SharedPreferences
import com.example.nativebridge.HapticManager
import com.example.nativebridge.HapticManager.HapticType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HapticManagerUnitTest {

  private class InMemorySharedPreferences : SharedPreferences {
    val map = mutableMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = map.toMutableMap()
    override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
      @Suppress("UNCHECKED_CAST")
      return (map[key] as? Set<String>)?.toMutableSet() ?: defValues
    }
    override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
    override fun contains(key: String?): Boolean = map.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
      private val pending = mutableMapOf<String, Any?>()
      private val removals = mutableSetOf<String>()
      private var clearAll = false

      override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
      override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values?.toSet() }
      override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
      override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
      override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
      override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
      override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
      override fun clear() = apply { clearAll = true }

      override fun commit(): Boolean {
        apply()
        return true
      }

      override fun apply() {
        if (clearAll) map.clear()
        removals.forEach { map.remove(it) }
        pending.forEach { (k, v) ->
          if (v == null) map.remove(k) else map[k] = v
        }
      }
    }
  }

  @Test
  fun enabledByDefaultAndCoversAllHapticTypes() {
    val prefs = InMemorySharedPreferences()
    var nowMs = 1000L
    val dispatched = mutableListOf<Int>()
    val manager = HapticManager(prefs = prefs, clockMs = { nowMs }, capabilityProvider = { true })

    assertTrue(manager.isEnabled())
    assertTrue(manager.hasHardwareSupport())

    for (kind in listOf("tap", "selection", "toggle", "press", "success", "error", "lock")) {
      nowMs += 200L
      val type = HapticType.fromWireKind(kind)
      assertTrue(manager.triggerWithDispatcher(hasTarget = true, type = type) { c ->
        dispatched.add(c)
        true
      })
    }
    assertEquals(7, dispatched.size)
  }

  @Test
  fun strictOffModeBlocksEveryOptionalHapticImmediately() {
    val prefs = InMemorySharedPreferences()
    var nowMs = 1000L
    val dispatched = mutableListOf<Int>()
    val manager = HapticManager(prefs = prefs, clockMs = { nowMs }, capabilityProvider = { true })

    manager.setEnabled(false)
    assertFalse(manager.isEnabled())

    for (type in HapticType.entries) {
      nowMs += 500L
      assertFalse(manager.triggerWithDispatcher(hasTarget = true, type = type) { c ->
        dispatched.add(c)
        true
      })
    }
    assertTrue(dispatched.isEmpty())
  }

  @Test
  fun preferencePersistsAcrossAppRestart() {
    val prefs = InMemorySharedPreferences()
    val firstSession = HapticManager(prefs = prefs, clockMs = { 1000L }, capabilityProvider = { true })
    assertTrue(firstSession.isEnabled())
    firstSession.setEnabled(false)

    // Simulated restart: fresh HapticManager reading same SharedPreferences store
    val restartedOff = HapticManager(prefs = prefs, clockMs = { 1500L }, capabilityProvider = { true })
    assertFalse(restartedOff.isEnabled())
    assertFalse(restartedOff.triggerWithDispatcher(hasTarget = true, type = HapticType.PRESS) { true })

    // Re-enable and verify restart persistence
    restartedOff.setEnabled(true)
    val restartedOn = HapticManager(prefs = prefs, clockMs = { 2000L }, capabilityProvider = { true })
    assertTrue(restartedOn.isEnabled())
    assertTrue(restartedOn.triggerWithDispatcher(hasTarget = true, type = HapticType.TOGGLE) { true })
  }

  @Test
  fun unsupportedDeviceCapabilityDegradesGracefullyWithoutVibration() {
    val prefs = InMemorySharedPreferences()
    val dispatched = mutableListOf<Int>()
    val manager = HapticManager(prefs = prefs, clockMs = { 3000L }, capabilityProvider = { false })

    assertFalse(manager.hasHardwareSupport())
    assertTrue(manager.isEnabled())
    assertFalse(manager.triggerWithDispatcher(hasTarget = true, type = HapticType.PRESS) { c ->
      dispatched.add(c)
      true
    })
    assertFalse(manager.triggerWithDispatcher(hasTarget = true, type = HapticType.ERROR) { c ->
      dispatched.add(c)
      true
    })
    assertTrue(dispatched.isEmpty())
  }

  @Test
  fun duplicateAndExcessiveRapidTriggersAreDeduplicated() {
    val prefs = InMemorySharedPreferences()
    var nowMs = 2000L
    val dispatched = mutableListOf<Int>()
    val manager = HapticManager(prefs = prefs, clockMs = { nowMs }, capabilityProvider = { true })

    assertTrue(manager.triggerWithDispatcher(true, HapticType.PRESS) { c -> dispatched.add(c); true })
    // Rapid duplicate within 42ms cooldown is suppressed
    nowMs += 15L
    assertFalse(manager.triggerWithDispatcher(true, HapticType.LIGHT_TAP) { c -> dispatched.add(c); true })
    nowMs += 15L
    assertFalse(manager.triggerWithDispatcher(true, HapticType.SELECTION) { c -> dispatched.add(c); true })
    // Outcome after >= 35ms (45ms elapsed) is permitted once
    nowMs += 15L
    assertTrue(manager.triggerWithDispatcher(true, HapticType.SUCCESS) { c -> dispatched.add(c); true })
    // Duplicate outcome within 110ms cooldown is suppressed
    nowMs += 60L
    assertFalse(manager.triggerWithDispatcher(true, HapticType.ERROR) { c -> dispatched.add(c); true })
    // Outcome after 110ms cooldown succeeds
    nowMs += 60L
    assertTrue(manager.triggerWithDispatcher(true, HapticType.ERROR) { c -> dispatched.add(c); true })

    assertEquals(3, dispatched.size)
  }

  @Test
  fun liveToggleSyncUpdatesImmediatelyWithoutRestart() {
    val prefs = InMemorySharedPreferences()
    var nowMs = 1000L
    val dispatched = mutableListOf<Int>()
    val manager = HapticManager(prefs = prefs, clockMs = { nowMs }, capabilityProvider = { true })

    assertTrue(manager.triggerWithDispatcher(true, HapticType.TOGGLE) { c -> dispatched.add(c); true })
    manager.setEnabled(false)
    nowMs += 500L
    assertFalse(manager.triggerWithDispatcher(true, HapticType.LIGHT_TAP) { c -> dispatched.add(c); true })
    manager.setEnabled(true)
    nowMs += 500L
    assertTrue(manager.triggerWithDispatcher(true, HapticType.TOGGLE) { c -> dispatched.add(c); true })

    assertEquals(2, dispatched.size)
  }
}
