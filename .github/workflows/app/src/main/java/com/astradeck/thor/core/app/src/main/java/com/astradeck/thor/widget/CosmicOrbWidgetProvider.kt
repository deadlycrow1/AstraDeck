package com.astradeck.thor.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.widget.RemoteViews
import com.astradeck.thor.R
import com.astradeck.thor.core.AstraPrefs
import com.astradeck.thor.core.ThorSystemBridge
import java.util.Locale

class CosmicOrbWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, mgr: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { updateSingleWidget(context, mgr, it) }
    }
    companion object {
        fun refreshAll(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            mgr.getAppWidgetIds(ComponentName(context, CosmicOrbWidgetProvider::class.java)).forEach { updateSingleWidget(context, mgr, it) }
        }
        private fun updateSingleWidget(context: Context, mgr: AppWidgetManager, widgetId: Int) {
            val t = ThorSystemBridge.readTelemetry(context); val prefs = AstraPrefs(context)
            val views = RemoteViews(context.packageName, R.layout.widget_cosmic_orb)
            views.setTextViewText(R.id.widget_telemetry, "Battery: ${t.batteryPercent}%${if (t.isCharging) "⚡" else ""}  |  ${String.format(Locale.US, "%.1f°C", t.batteryTempC)}")
            views.setTextViewText(R.id.widget_storage, "RAM: ${String.format(Locale.US, "%.1f", t.freeRamGb)} GB  |  Free: ${String.format(Locale.US, "%.1f", t.internalFreeGb)} GB")
            views.setTextViewText(R.id.widget_backup, "Last Vault: ${prefs.getLastBackupLabel()}")
            val (intent, opts) = ThorSystemBridge.buildBottomDeckIntent(context)
            val pi = PendingIntent.getActivity(context, widgetId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE, opts.toBundle())
            views.setOnClickPendingIntent(R.id.widget_beam_btn, pi)
            mgr.updateAppWidget(widgetId, views)
        }
    }
}
