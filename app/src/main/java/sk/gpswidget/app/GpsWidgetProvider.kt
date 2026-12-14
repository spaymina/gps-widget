package sk.gpswidget.app

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import java.util.Locale
import kotlin.concurrent.thread

class GpsWidgetProvider : AppWidgetProvider() {

    companion object {
        const val ACTION_TOGGLE = "sk.gpswidget.app.ACTION_TOGGLE"
        const val ACTION_TICK = "sk.gpswidget.app.ACTION_TICK"
        const val PREFS_NAME = "GpsWidgetPrefs"
        const val KEY_ENABLED = "is_enabled"
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        updateAllWidgets(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        when (intent.action) {
            ACTION_TOGGLE -> {
                val current = prefs.getBoolean(KEY_ENABLED, true)
                val nextState = !current
                prefs.edit().putBoolean(KEY_ENABLED, nextState).apply()
                if (nextState) {
                    scheduleNextTick(context)
                } else {
                    cancelTick(context)
                }
                updateAllWidgets(context)
            }
            ACTION_TICK, AppWidgetManager.ACTION_APPWIDGET_UPDATE -> {
                updateAllWidgets(context)
            }
        }
    }

    override fun onDisabled(context: Context) {
        cancelTick(context)
    }

    private fun updateAllWidgets(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, GpsWidgetProvider::class.java))
        if (ids.isEmpty()) return

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val isEnabled = prefs.getBoolean(KEY_ENABLED, true)

        val views = RemoteViews(context.packageName, R.layout.widget_layout)

        val toggleIntent = Intent(context, GpsWidgetProvider::class.java).apply {
            action = ACTION_TOGGLE
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val togglePending = PendingIntent.getBroadcast(context, 0, toggleIntent, flags)
        views.setOnClickPendingIntent(R.id.btn_toggle, togglePending)

        if (!isEnabled) {
            views.setTextViewText(R.id.btn_toggle, "OFF")
            views.setTextColor(R.id.btn_toggle, Color.parseColor("#88FFFFFF"))
            views.setInt(R.id.btn_toggle, "setBackgroundResource", android.R.color.transparent)
            views.setViewVisibility(R.id.icon_no_gps, View.GONE)
            views.setViewVisibility(R.id.icon_no_wifi, View.GONE)
            views.setTextViewText(R.id.txt_location, "")
            views.setTextViewText(R.id.txt_altitude, "OFF")
            views.setTextViewText(R.id.txt_coords, "")
            manager.updateAppWidget(ids, views)
            return
        }

        views.setTextViewText(R.id.btn_toggle, "ON")
        views.setTextColor(R.id.btn_toggle, Color.WHITE)
        views.setInt(R.id.btn_toggle, "setBackgroundResource", R.drawable.bg_corner_triangle)
        scheduleNextTick(context)

        val hasFine = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
                context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
                context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

        if (!hasFine && !hasCoarse) {
            views.setViewVisibility(R.id.icon_no_gps, View.VISIBLE)
            views.setViewVisibility(R.id.icon_no_wifi, View.GONE)
            views.setTextViewText(R.id.txt_location, "")
            views.setTextViewText(R.id.txt_altitude, "-- m")
            views.setTextViewText(R.id.txt_coords, "")
            manager.updateAppWidget(ids, views)
            return
        }

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = lm.getProviders(true)
        var bestLocation: Location? = null
        for (provider in providers) {
            try {
                val l = lm.getLastKnownLocation(provider) ?: continue
                if (bestLocation == null || l.accuracy < bestLocation.accuracy) {
                    bestLocation = l
                }
            } catch (_: SecurityException) { }
        }

        if (bestLocation == null) {
            views.setViewVisibility(R.id.icon_no_gps, View.VISIBLE)
            views.setViewVisibility(R.id.icon_no_wifi, View.GONE)
            views.setTextViewText(R.id.txt_location, "")
            views.setTextViewText(R.id.txt_altitude, "-- m")
            views.setTextViewText(R.id.txt_coords, "")
            manager.updateAppWidget(ids, views)
            return
        }

        // GPS signál je dostupný -> skryjeme červenú ikonu satelitu
        views.setViewVisibility(R.id.icon_no_gps, View.GONE)

        val lat = bestLocation.latitude
        val lon = bestLocation.longitude
        // Geoidná korekcia pre Dánsko (-38 m)
        val alt = if (bestLocation.hasAltitude()) (bestLocation.altitude - 38.0).toInt() else 0

        views.setTextViewText(R.id.txt_altitude, if (bestLocation.hasAltitude()) "$alt m" else "-- m")
        views.setTextViewText(R.id.txt_coords, String.format(Locale.US, "%.4f°, %.4f°", lat, lon))
        manager.updateAppWidget(ids, views)

        thread {
            var placeName = ""
            var isOffline = false
            try {
                if (Geocoder.isPresent()) {
                    val geocoder = Geocoder(context, Locale.getDefault())
                    @Suppress("DEPRECATION")
                    val list = geocoder.getFromLocation(lat, lon, 1)
                    if (!list.isNullOrEmpty()) {
                        val addr = list[0]
                        val city = addr.locality ?: addr.subAdminArea ?: addr.adminArea
                        val street = addr.thoroughfare
                        placeName = when {
                            !city.isNullOrBlank() && !street.isNullOrBlank() -> "$city\n$street"
                            !city.isNullOrBlank() -> city
                            !street.isNullOrBlank() -> street
                            else -> addr.getAddressLine(0) ?: ""
                        }
                    } else {
                        isOffline = true
                    }
                } else {
                    isOffline = true
                }
            } catch (_: Exception) {
                isOffline = true
            }

            val updatedViews = RemoteViews(context.packageName, R.layout.widget_layout)
            if (isOffline) {
                updatedViews.setViewVisibility(R.id.icon_no_wifi, View.VISIBLE)
                updatedViews.setTextViewText(R.id.txt_location, "")
            } else {
                updatedViews.setViewVisibility(R.id.icon_no_wifi, View.GONE)
                updatedViews.setTextViewText(R.id.txt_location, placeName)
            }
            manager.partiallyUpdateAppWidget(ids, updatedViews)
        }
    }

    private fun scheduleNextTick(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, GpsWidgetProvider::class.java).apply {
            action = ACTION_TICK
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = PendingIntent.getBroadcast(context, 1, intent, flags)
        val triggerAt = System.currentTimeMillis() + 60_000L

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
        } else {
            alarmManager.setExact(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
        }
    }

    private fun cancelTick(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, GpsWidgetProvider::class.java).apply {
            action = ACTION_TICK
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = PendingIntent.getBroadcast(context, 1, intent, flags)
        alarmManager.cancel(pendingIntent)
    }
}
