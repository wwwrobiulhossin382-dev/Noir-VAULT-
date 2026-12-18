package com.example.nativebridge

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.example.MainActivity
import com.example.R
import com.example.autofill.VaultAutofillStore

class NoirWidgetProvider : AppWidgetProvider() {

  override fun onReceive(context: Context, intent: Intent) {
    super.onReceive(context, intent)
    if (intent.action == ACTION_QUICK_LOCK) {
      VaultAutofillStore.lockSession()
      context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        .putBoolean(KEY_LOCKED, true)
        .apply()
      refreshAllWidgets(context)
      val lockLaunch = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        putExtra("quick_lock", true)
      }
      try {
        context.startActivity(lockLaunch)
      } catch (_: Throwable) {
      }
    }
  }

  override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
    for (widgetId in appWidgetIds) {
      updateWidget(context, appWidgetManager, widgetId)
    }
  }

  companion object {
    const val ACTION_QUICK_LOCK = "com.example.ACTION_QUICK_LOCK"
    private const val PREFS_NAME = "noir_vault_widget_prefs"
    private const val KEY_COUNT = "fav_count"
    private const val KEY_TITLES = "fav_titles"
    private const val KEY_LOCKED = "is_locked_badge"

    fun setLockedState(context: Context, locked: Boolean) {
      context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        .putBoolean(KEY_LOCKED, locked)
        .apply()
      refreshAllWidgets(context)
    }

    fun saveSummaryAndUpdate(context: Context, count: Int, privacySafeTitles: String) {
      context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        .putInt(KEY_COUNT, count.coerceAtLeast(0))
        .putString(KEY_TITLES, privacySafeTitles.take(180))
        .putBoolean(KEY_LOCKED, false)
        .apply()
      refreshAllWidgets(context)
    }

    private fun refreshAllWidgets(context: Context) {
      val manager = AppWidgetManager.getInstance(context)
      val component = ComponentName(context, NoirWidgetProvider::class.java)
      val ids = manager.getAppWidgetIds(component)
      for (id in ids) {
        updateWidget(context, manager, id)
      }
    }

    private fun updateWidget(context: Context, manager: AppWidgetManager, widgetId: Int) {
      val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      val count = prefs.getInt(KEY_COUNT, 0)
      val isLocked = prefs.getBoolean(KEY_LOCKED, false)
      val titles = prefs.getString(KEY_TITLES, "")?.trim().orEmpty()

      val views = RemoteViews(context.packageName, R.layout.noir_vault_widget)
      val badgeText = when {
        isLocked -> context.getString(R.string.widget_state_locked)
        count > 0 -> "$count PINNED"
        else -> context.getString(R.string.widget_locked_badge)
      }
      views.setTextViewText(R.id.widget_badge, badgeText)
      views.setTextViewText(
        R.id.widget_summary,
        if (titles.isNotEmpty()) titles else context.getString(R.string.widget_default_summary)
      )

      val launchIntent = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        putExtra("open_tab", "favorites")
      }
      val pendingIntent = PendingIntent.getActivity(
        context,
        101,
        launchIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
      )
      views.setOnClickPendingIntent(R.id.widget_root, pendingIntent)

      val lockIntent = Intent(context, NoirWidgetProvider::class.java).apply {
        action = ACTION_QUICK_LOCK
      }
      val lockPending = PendingIntent.getBroadcast(
        context,
        102,
        lockIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
      )
      views.setOnClickPendingIntent(R.id.widget_quick_lock_btn, lockPending)
      manager.updateAppWidget(widgetId, views)
    }
  }
}
