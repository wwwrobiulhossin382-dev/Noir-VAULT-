package com.example.nativebridge

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View

class HapticManager private constructor(
  private val prefs: SharedPreferences,
  private val appContext: Context?,
  private val clockMs: () -> Long,
  private val capabilityProvider: (() -> Boolean)?,
  private val mainThreadChecker: () -> Boolean
) {

  constructor(context: Context) : this(
    prefs = context.applicationContext.getSharedPreferences(NATIVE_PREFS, Context.MODE_PRIVATE),
    appContext = context.applicationContext,
    clockMs = { SystemClock.elapsedRealtime() },
    capabilityProvider = null,
    mainThreadChecker = { Looper.myLooper() == Looper.getMainLooper() }
  )

  internal constructor(
    prefs: SharedPreferences,
    clockMs: () -> Long = { SystemClock.elapsedRealtime() },
    capabilityProvider: () -> Boolean = { true },
    mainThreadChecker: () -> Boolean = { true }
  ) : this(
    prefs = prefs,
    appContext = null,
    clockMs = clockMs,
    capabilityProvider = capabilityProvider,
    mainThreadChecker = mainThreadChecker
  )

  enum class HapticType(val isOutcome: Boolean) {
    LIGHT_TAP(false),
    SELECTION(false),
    PRESS(false),
    TOGGLE(false),
    LOCK(true),
    SUCCESS(true),
    ERROR(true);

    companion object {
      fun fromWireKind(kind: String?): HapticType {
        return when (kind?.trim()?.lowercase()) {
          "selection", "select", "chip", "radio", "checkbox", "tab" -> SELECTION
          "toggle", "switch" -> TOGGLE
          "press", "button", "key", "keypad", "heavy" -> PRESS
          "lock" -> LOCK
          "success", "confirm" -> SUCCESS
          "error", "reject", "fail" -> ERROR
          else -> LIGHT_TAP
        }
      }
    }
  }

  private val lock = Any()

  @Volatile
  private var enabledState: Boolean = prefs.getBoolean(KEY_HAPTIC_ENABLED, true)

  @Volatile
  private var cachedHardwareSupport: Boolean? = null

  private var lastTriggerMs: Long = -10_000L
  private var lastTriggerOutcome: Boolean = false

  fun isEnabled(): Boolean = enabledState

  fun setEnabled(enabled: Boolean) {
    synchronized(lock) {
      enabledState = enabled
      prefs.edit().putBoolean(KEY_HAPTIC_ENABLED, enabled).apply()
      if (!enabled) {
        lastTriggerMs = -10_000L
        lastTriggerOutcome = false
      }
    }
  }

  fun hasHardwareSupport(): Boolean {
    capabilityProvider?.let { provider ->
      return try {
        provider()
      } catch (_: Throwable) {
        false
      }
    }
    cachedHardwareSupport?.let { return it }
    val detected = detectHardwareVibrator()
    cachedHardwareSupport = detected
    return detected
  }

  private fun detectHardwareVibrator(): Boolean {
    val ctx = appContext ?: return false
    return try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val vm = ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        vm?.defaultVibrator?.hasVibrator() ?: false
      } else {
        @Suppress("DEPRECATION")
        val vib = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        vib?.hasVibrator() ?: false
      }
    } catch (_: Throwable) {
      false
    }
  }

  fun trigger(view: View?, kind: String?): Boolean {
    return trigger(view, HapticType.fromWireKind(kind))
  }

  fun trigger(view: View?, type: HapticType): Boolean {
    val target = view ?: return false
    return triggerWithDispatcher(hasTarget = true, type = type) { feedbackConstant ->
      if (mainThreadChecker()) {
        dispatchToView(target, feedbackConstant)
      } else {
        target.post {
          if (enabledState) {
            dispatchToView(target, feedbackConstant)
          }
        }
        true
      }
    }
  }

  internal fun triggerWithDispatcher(
    hasTarget: Boolean,
    type: HapticType,
    dispatcher: (Int) -> Boolean
  ): Boolean {
    if (!enabledState || !hasTarget) return false
    if (!hasHardwareSupport()) return false

    synchronized(lock) {
      if (!enabledState) return false
      val now = clockMs()
      val elapsed = now - lastTriggerMs
      if (elapsed >= 0L) {
        val minCooldown = when {
          type.isOutcome && lastTriggerOutcome -> OUTCOME_COOLDOWN_MS
          type.isOutcome && !lastTriggerOutcome -> OUTCOME_AFTER_TAP_MS
          else -> INTERACTION_COOLDOWN_MS
        }
        if (elapsed < minCooldown) {
          return false
        }
      }
      lastTriggerMs = now
      lastTriggerOutcome = type.isOutcome
    }

    return dispatcher(resolveFeedbackConstant(type))
  }

  fun resolveFeedbackConstant(type: HapticType): Int {
    return when (type) {
      HapticType.LIGHT_TAP -> HapticFeedbackConstants.CLOCK_TICK
      HapticType.SELECTION -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
        HapticFeedbackConstants.TEXT_HANDLE_MOVE
      } else {
        HapticFeedbackConstants.CLOCK_TICK
      }
      HapticType.TOGGLE -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
        HapticFeedbackConstants.KEYBOARD_PRESS
      } else {
        HapticFeedbackConstants.VIRTUAL_KEY
      }
      HapticType.PRESS -> HapticFeedbackConstants.KEYBOARD_TAP
      HapticType.LOCK -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        HapticFeedbackConstants.CONTEXT_CLICK
      } else {
        HapticFeedbackConstants.KEYBOARD_TAP
      }
      HapticType.SUCCESS -> when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> HapticFeedbackConstants.CONFIRM
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.M -> HapticFeedbackConstants.CONTEXT_CLICK
        else -> HapticFeedbackConstants.KEYBOARD_TAP
      }
      HapticType.ERROR -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        HapticFeedbackConstants.REJECT
      } else {
        HapticFeedbackConstants.LONG_PRESS
      }
    }
  }

  private fun dispatchToView(target: View, feedbackConstant: Int): Boolean {
    return try {
      if (!enabledState) return false
      target.isHapticFeedbackEnabled = true
      target.performHapticFeedback(feedbackConstant)
    } catch (_: Throwable) {
      false
    }
  }

  companion object {
    const val NATIVE_PREFS = "noir_vault_native_prefs"
    const val KEY_HAPTIC_ENABLED = "haptic_feedback_enabled"
    const val INTERACTION_COOLDOWN_MS = 42L
    const val OUTCOME_AFTER_TAP_MS = 35L
    const val OUTCOME_COOLDOWN_MS = 110L
  }
}
