package com.example.nativebridge

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.example.MainActivity
import com.example.R
import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

class VaultHardwareController(
  private val activity: Activity,
  private val mediaStore: VaultMediaVaultStore,
  private val onNetworkChanged: (Boolean, String) -> Unit,
  private val onPanicTriggered: (String) -> Unit
) : SensorEventListener {

  private val connectivityManager =
    activity.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
  private val sensorManager =
    activity.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

  private var networkRegistered = false
  private var panicEnabled = false
  private var panicFaceDown = true
  private var panicShakeSensitivity = "medium"
  private var vaultUnlocked = false
  private var isActivityResumed = false
  private var sensorsRegistered = false

  private var wasFaceUpRecently = false
  private var faceDownStartMs = 0L
  private var lastShakePeakMs = 0L
  private var shakeCount = 0
  private var lastGravityMag = SensorManager.GRAVITY_EARTH

  private val networkCallback = object : ConnectivityManager.NetworkCallback() {
    override fun onAvailable(network: Network) {
      pushCurrentNetworkState()
    }

    override fun onLost(network: Network) {
      pushCurrentNetworkState()
    }

    override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
      pushCurrentNetworkState()
    }
  }

  fun registerNetworkMonitor() {
    if (networkRegistered || connectivityManager == null) return
    try {
      connectivityManager.registerDefaultNetworkCallback(networkCallback)
      networkRegistered = true
    } catch (_: Throwable) {
    }
    pushCurrentNetworkState()
  }

  fun unregisterNetworkMonitor() {
    if (!networkRegistered || connectivityManager == null) return
    try {
      connectivityManager.unregisterNetworkCallback(networkCallback)
    } catch (_: Throwable) {
    }
    networkRegistered = false
  }

  fun pushCurrentNetworkState() {
    val cm = connectivityManager ?: return
    try {
      val active = cm.activeNetwork
      val caps = if (active != null) cm.getNetworkCapabilities(active) else null
      val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
      val transport = when {
        caps == null -> "offline"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
        else -> "online"
      }
      onNetworkChanged(online, transport)
    } catch (_: Throwable) {
    }
  }

  fun configurePanicLock(enabled: Boolean, faceDown: Boolean, shakeSensitivity: String, unlocked: Boolean) {
    panicEnabled = enabled
    panicFaceDown = faceDown
    panicShakeSensitivity = shakeSensitivity
    vaultUnlocked = unlocked
    updateSensorRegistration(isResumed = isActivityResumed)
  }

  fun setForegroundState(isResumed: Boolean) {
    isActivityResumed = isResumed
    updateSensorRegistration(isResumed)
  }

  private fun updateSensorRegistration(isResumed: Boolean) {
    val shouldListen = isResumed && panicEnabled && vaultUnlocked
    if (shouldListen && !sensorsRegistered) {
      val accel = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
      if (accel != null) {
        wasFaceUpRecently = false
        faceDownStartMs = 0L
        shakeCount = 0
        sensorManager.registerListener(this, accel, SensorManager.SENSOR_DELAY_UI)
        sensorsRegistered = true
      }
    } else if (!shouldListen && sensorsRegistered) {
      sensorManager?.unregisterListener(this)
      sensorsRegistered = false
      faceDownStartMs = 0L
      shakeCount = 0
    }
  }

  override fun onSensorChanged(event: SensorEvent?) {
    if (event == null || event.sensor.type != Sensor.TYPE_ACCELEROMETER || !vaultUnlocked || !panicEnabled) return
    val x = event.values[0]
    val y = event.values[1]
    val z = event.values[2]
    val now = SystemClock.elapsedRealtime()

    if (panicFaceDown) {
      if (z > 4.5f) {
        wasFaceUpRecently = true
        faceDownStartMs = 0L
      } else if (wasFaceUpRecently && z < -8.2f) {
        if (faceDownStartMs == 0L) faceDownStartMs = now
        else if (now - faceDownStartMs > 320L) {
          wasFaceUpRecently = false
          faceDownStartMs = 0L
          onPanicTriggered("face_down")
          return
        }
      } else if (z > -6.0f) {
        faceDownStartMs = 0L
      }
    }

    if (panicShakeSensitivity != "off") {
      val mag = sqrt(x * x + y * y + z * z)
      lastGravityMag = 0.8f * lastGravityMag + 0.2f * mag
      val delta = mag - lastGravityMag
      val threshold = when (panicShakeSensitivity) {
        "high" -> 11.5f
        "low" -> 21.0f
        else -> 15.5f
      }
      if (delta > threshold) {
        if (now - lastShakePeakMs < 750L) {
          shakeCount += 1
        } else {
          shakeCount = 1
        }
        lastShakePeakMs = now
        if (shakeCount >= 2) {
          shakeCount = 0
          onPanicTriggered("shake")
        }
      }
    }
  }

  override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

  fun getActiveLauncherIcon(): String {
    val prefs = activity.getSharedPreferences(NATIVE_PREFS, Context.MODE_PRIVATE)
    val saved = prefs.getString("active_icon", null)
    if (!saved.isNullOrBlank() && ICON_ALIASES.containsKey(saved)) {
      return saved
    }
    return try {
      val pm = activity.packageManager
      ICON_ALIASES.entries.firstOrNull { (_, className) ->
        pm.getComponentEnabledSetting(ComponentName(activity.packageName, className)) ==
          PackageManager.COMPONENT_ENABLED_STATE_ENABLED
      }?.key ?: "classic"
    } catch (_: Throwable) {
      "classic"
    }
  }

  fun switchLauncherIcon(style: String): Boolean {
    if (!ICON_ALIASES.containsKey(style)) return false
    val pm = activity.packageManager
    val prefs = activity.getSharedPreferences(NATIVE_PREFS, Context.MODE_PRIVATE)
    return try {
      val targetClass = ICON_ALIASES[style] ?: return false
      val targetState = pm.getComponentEnabledSetting(ComponentName(activity.packageName, targetClass))
      val alreadyTargetEnabled = targetState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
        (style == "classic" && targetState == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
      var anyOtherEnabled = false
      for ((key, className) in ICON_ALIASES) {
        if (key == style) continue
        val st = pm.getComponentEnabledSetting(ComponentName(activity.packageName, className))
        if (st == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
          (key == "classic" && st == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        ) {
          anyOtherEnabled = true
          break
        }
      }
      if (alreadyTargetEnabled && !anyOtherEnabled) {
        if (prefs.getString("active_icon", null) != style) {
          prefs.edit().putString("active_icon", style).apply()
        }
        return true
      }

      // Enable target first so launcher always retains a valid MAIN/LAUNCHER entry, then disable others.
      pm.setComponentEnabledSetting(
        ComponentName(activity.packageName, targetClass),
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
        PackageManager.DONT_KILL_APP
      )
      ICON_ALIASES.forEach { (key, className) ->
        if (key != style) {
          val cn = ComponentName(activity.packageName, className)
          if (pm.getComponentEnabledSetting(cn) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
            pm.setComponentEnabledSetting(
              cn,
              PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
              PackageManager.DONT_KILL_APP
            )
          }
        }
      }
      prefs.edit().putString("active_icon", style).apply()
      true
    } catch (_: Throwable) {
      false
    }
  }

  fun performHaptic(view: View?, kind: String) {
    val target = view ?: return
    target.post {
      val feedback = when (kind) {
        "toggle" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
          HapticFeedbackConstants.KEYBOARD_PRESS
        } else {
          HapticFeedbackConstants.VIRTUAL_KEY
        }
        "success" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          HapticFeedbackConstants.CONFIRM
        } else {
          HapticFeedbackConstants.CONTEXT_CLICK
        }
        "error" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          HapticFeedbackConstants.REJECT
        } else {
          HapticFeedbackConstants.LONG_PRESS
        }
        "heavy" -> HapticFeedbackConstants.LONG_PRESS
        else -> HapticFeedbackConstants.KEYBOARD_TAP
      }
      try {
        target.performHapticFeedback(feedback)
      } catch (_: Throwable) {
      }
    }
  }

  fun showPrivacySafeNotification(title: String, body: String, notifId: Int) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      val granted = ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
      if (!granted) return
    }
    val nm = activity.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
    val isBn = activity.getSharedPreferences(NATIVE_PREFS, Context.MODE_PRIVATE)
      .getString("app_lang", "en") == "bn"
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val channel = NotificationChannel(
        CHANNEL_ID,
        if (isBn) "NOIR VAULT নিরাপত্তা সতর্কতা" else "NOIR VAULT Security Alerts",
        NotificationManager.IMPORTANCE_DEFAULT
      ).apply {
        description = if (isBn) {
          "মেয়াদ শেষ, ব্যাকআপ এবং অনুপ্রবেশ সতর্কতা (কোনো গোপন তথ্য নয়)"
        } else {
          "Expiry reminders, backup reminders, and intruder alerts (zero secrets)"
        }
      }
      nm.createNotificationChannel(channel)
    }

    val openIntent = Intent(activity, MainActivity::class.java).apply {
      flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    val pending = PendingIntent.getActivity(
      activity, notifId, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    val notif = NotificationCompat.Builder(activity, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_noir_notification)
      .setContentTitle(title)
      .setContentText(body)
      .setAutoCancel(true)
      .setContentIntent(pending)
      .build()
    nm.notify(notifId, notif)
  }

  fun captureIntruderPhoto(
    lifecycleOwner: LifecycleOwner,
    onCaptured: (Boolean, String, String) -> Unit
  ) {
    if (ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
      onCaptured(false, "", "CAMERA_PERMISSION_DENIED")
      return
    }
    activity.runOnUiThread {
      val future = ProcessCameraProvider.getInstance(activity)
      future.addListener({
        var provider: ProcessCameraProvider? = null
        try {
          provider = future.get()
          val imageCapture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
          val selector = if (provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
            CameraSelector.DEFAULT_FRONT_CAMERA
          } else {
            CameraSelector.DEFAULT_BACK_CAMERA
          }
          provider.unbindAll()
          provider.bindToLifecycle(lifecycleOwner, selector, imageCapture)

          val boundProvider = provider
          imageCapture.takePicture(
            ContextCompat.getMainExecutor(activity),
            object : ImageCapture.OnImageCapturedCallback() {
              override fun onCaptureSuccess(image: ImageProxy) {
                try {
                  val buffer = image.planes[0].buffer
                  val bytes = ByteArray(buffer.remaining())
                  buffer.get(bytes)
                  val meta = mediaStore.encryptAndStoreBytes(
                    bytes,
                    "intruder_${System.currentTimeMillis()}.jpg",
                    "image/jpeg"
                  )
                  bytes.fill(0)
                  onCaptured(true, meta.toString(), "")
                } catch (t: Throwable) {
                  onCaptured(false, "", t.message ?: "INTRUDER_ENCRYPT_ERROR")
                } finally {
                  image.close()
                  boundProvider.unbindAll()
                }
              }

              override fun onError(exception: ImageCaptureException) {
                boundProvider.unbindAll()
                onCaptured(false, "", exception.message ?: "CAPTURE_FAILED")
              }
            }
          )
        } catch (t: Throwable) {
          provider?.unbindAll()
          onCaptured(false, "", t.message ?: "CAMERA_BIND_FAILED")
        }
      }, ContextCompat.getMainExecutor(activity))
    }
  }

  companion object {
    private const val CHANNEL_ID = "noir_vault_security_alerts"
    private const val NATIVE_PREFS = "noir_vault_native_prefs"
    private val ICON_ALIASES = mapOf(
      "classic" to "com.example.MainActivityAliasClassic",
      "classic_light" to "com.example.MainActivityAliasClassicLight",
      "emerald" to "com.example.MainActivityAliasEmerald",
      "emerald_light" to "com.example.MainActivityAliasEmeraldLight",
      "metallic" to "com.example.MainActivityAliasMetallic",
      "metallic_light" to "com.example.MainActivityAliasMetallicLight",
      "monochrome" to "com.example.MainActivityAliasMonochrome",
      "monochrome_light" to "com.example.MainActivityAliasMonochromeLight",
      "luxury" to "com.example.MainActivityAliasLuxury",
      "luxury_light" to "com.example.MainActivityAliasLuxuryLight",
      "geometric" to "com.example.MainActivityAliasGeometric",
      "geometric_light" to "com.example.MainActivityAliasGeometricLight",
      "silver" to "com.example.MainActivityAliasSilver",
      "silver_light" to "com.example.MainActivityAliasSilverLight",
      "crimson" to "com.example.MainActivityAliasCrimson",
      "crimson_light" to "com.example.MainActivityAliasCrimsonLight"
    )
  }
}
