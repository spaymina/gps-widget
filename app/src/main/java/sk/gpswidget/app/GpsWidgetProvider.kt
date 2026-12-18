package sk.gpswidget.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.Geocoder
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.concurrent.thread

class GpsWidgetProvider : AppWidgetProvider() {

    companion object {
        const val ACTION_TOGGLE = "sk.gpswidget.app.ACTION_TOGGLE"
        const val ACTION_TICK = "sk.gpswidget.app.ACTION_TICK"
        const val PREFS_NAME = "GpsWidgetPrefs"
        const val KEY_ENABLED = "is_enabled"
        const val KEY_USED_SATS = "used_sats"
        const val KEY_VISIBLE_SATS = "visible_sats"
        const val KEY_LAST_GEO_LAT = "last_geo_lat"
        const val KEY_LAST_GEO_LON = "last_geo_lon"
        const val KEY_LAST_GEO_NAME = "last_geo_name"

        private var activeLocListener: LocationListener? = null
        private var activeGnssCallback: GnssStatus.Callback? = null
        private var isGeocodingRunning = false
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        updateAllWidgets(context, null)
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
                    cleanupGps(context)
                }
                val pending = goAsync()
                updateAllWidgets(context, pending)
            }
            ACTION_TICK, AppWidgetManager.ACTION_APPWIDGET_UPDATE -> {
                val pending = goAsync()
                updateAllWidgets(context, pending)
            }
        }
    }

    override fun onDisabled(context: Context) {
        cancelTick(context)
        cleanupGps(context)
    }

    private fun cleanupGps(context: Context) {
        try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            activeLocListener?.let {
                lm.removeUpdates(it)
                activeLocListener = null
            }
            activeGnssCallback?.let {
                lm.unregisterGnssStatusCallback(it)
                activeGnssCallback = null
            }
        } catch (_: Exception) { }
    }

    @SuppressLint("MissingPermission")
    private fun updateAllWidgets(context: Context, pendingResult: BroadcastReceiver.PendingResult?) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, GpsWidgetProvider::class.java))
        if (ids.isEmpty()) {
            try { pendingResult?.finish() } catch (_: Exception) { }
            return
        }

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
            views.setTextViewText(R.id.txt_satellites, "")
            views.setTextViewText(R.id.txt_coords, "")
            manager.updateAppWidget(ids, views)
            try { pendingResult?.finish() } catch (_: Exception) { }
            return
        }

        views.setTextViewText(R.id.btn_toggle, "ON")
        views.setTextColor(R.id.btn_toggle, Color.WHITE)
        views.setInt(R.id.btn_toggle, "setBackgroundResource", R.drawable.bg_corner_circle)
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
            views.setTextViewText(R.id.txt_satellites, "S: --/-- ±--m")
            views.setTextViewText(R.id.txt_coords, "")
            manager.updateAppWidget(ids, views)
            try { pendingResult?.finish() } catch (_: Exception) { }
            return
        }

        manager.updateAppWidget(ids, views)

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        cleanupGps(context)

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

        if (bestLocation != null) {
            renderLocation(context, manager, ids, bestLocation, fetchGeocode = true)
        } else {
            val noLocViews = RemoteViews(context.packageName, R.layout.widget_layout)
            noLocViews.setViewVisibility(R.id.icon_no_gps, View.VISIBLE)
            noLocViews.setTextViewText(R.id.txt_altitude, "-- m")
            noLocViews.setTextViewText(R.id.txt_satellites, "S: 0/0 ±--m")
            manager.partiallyUpdateAppWidget(ids, noLocViews)
        }

        if (hasFine && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            val mainHandler = Handler(Looper.getMainLooper())
            var currentLocation: Location? = bestLocation

            val gnssCallback = object : GnssStatus.Callback() {
                override fun onSatelliteStatusChanged(status: GnssStatus) {
                    val visible = status.satelliteCount
                    var used = 0
                    for (i in 0 until visible) {
                        if (status.usedInFix(i)) used++
                    }
                    prefs.edit()
                        .putInt(KEY_USED_SATS, used)
                        .putInt(KEY_VISIBLE_SATS, visible)
                        .apply()

                    val acc = if (currentLocation?.hasAccuracy() == true) currentLocation!!.accuracy.toInt() else 0
                    val satViews = RemoteViews(context.packageName, R.layout.widget_layout)
                    satViews.setTextViewText(R.id.txt_satellites, "S: $used/$visible ±${acc}m")
                    manager.partiallyUpdateAppWidget(ids, satViews)
                }
            }

            val locListener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    currentLocation = location
                    renderLocation(context, manager, ids, location, fetchGeocode = true)
                }
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
            }

            activeGnssCallback = gnssCallback
            activeLocListener = locListener

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    lm.registerGnssStatusCallback(ContextCompat.getMainExecutor(context), gnssCallback)
                } else {
                    @Suppress("DEPRECATION")
                    lm.registerGnssStatusCallback(gnssCallback, mainHandler)
                }

                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, locListener, Looper.getMainLooper())
                mainHandler.postDelayed({
                    cleanupGps(context)
                    try { pendingResult?.finish() } catch (_: Exception) { }
                }, 4000L)
            } catch (_: Exception) {
                cleanupGps(context)
                try { pendingResult?.finish() } catch (_: Exception) { }
            }
        } else {
            try { pendingResult?.finish() } catch (_: Exception) { }
        }
    }

    private fun renderLocation(
        context: Context,
        manager: AppWidgetManager,
        ids: IntArray,
        location: Location,
        fetchGeocode: Boolean
    ) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val extraSats = location.extras?.getInt("satellites", 0) ?: 0
        val savedUsed = prefs.getInt(KEY_USED_SATS, 0)
        val savedVisible = prefs.getInt(KEY_VISIBLE_SATS, 0)

        val usedSats = if (savedUsed > 0) savedUsed else extraSats
        val visibleSats = if (savedVisible > 0) savedVisible else extraSats

        val views = RemoteViews(context.packageName, R.layout.widget_layout)
        views.setViewVisibility(R.id.icon_no_gps, View.GONE)

        val lat = location.latitude
        val lon = location.longitude
        val alt = if (location.hasAltitude()) (location.altitude - 38.0).toInt() else 0
        val acc = if (location.hasAccuracy()) location.accuracy.toInt() else 0

        val altText = if (location.hasAltitude()) "$alt" else "--"
        val dirText = if (location.hasBearing() && (!location.hasSpeed() || location.speed > 1.0f)) {
            " • ${getCardinalDirection(location.bearing)} (${location.bearing.toInt()}°)"
        } else {
            ""
        }
        views.setTextViewText(R.id.txt_altitude, "$altText$dirText")
        views.setTextViewText(R.id.txt_satellites, "S: $usedSats/$visibleSats ±${acc}m")
        views.setTextViewText(R.id.txt_coords, String.format(Locale.US, "%.4f°, %.4f°", lat, lon))
        manager.partiallyUpdateAppWidget(ids, views)

        if (!fetchGeocode) return

        val lastGeoLat = prefs.getFloat(KEY_LAST_GEO_LAT, 0f).toDouble()
        val lastGeoLon = prefs.getFloat(KEY_LAST_GEO_LON, 0f).toDouble()
        val lastGeoName = prefs.getString(KEY_LAST_GEO_NAME, "") ?: ""

        if (lastGeoLat != 0.0 && lastGeoLon != 0.0 && lastGeoName.isNotEmpty()) {
            val results = FloatArray(1)
            Location.distanceBetween(lat, lon, lastGeoLat, lastGeoLon, results)
            if (results[0] < 30f) {
                val cachedViews = RemoteViews(context.packageName, R.layout.widget_layout)
                cachedViews.setViewVisibility(R.id.icon_no_wifi, View.GONE)
                cachedViews.setTextViewText(R.id.txt_location, lastGeoName)
                manager.partiallyUpdateAppWidget(ids, cachedViews)
                return
            }
        }

        if (isGeocodingRunning) return
        isGeocodingRunning = true

        thread {
            try {
                val db = LocationCacheDb(context)
                var placeName = db.findNearest(lat, lon, 20f) ?: ""
                var isOffline = false

                if (placeName.isEmpty()) {
                    try {
                        if (Geocoder.isPresent()) {
                            val geocoder = Geocoder(context, Locale.getDefault())
                            @Suppress("DEPRECATION")
                            val list = geocoder.getFromLocation(lat, lon, 1)
                            if (!list.isNullOrEmpty()) {
                                val addr = list[0]
                                val city = addr.locality ?: addr.subAdminArea ?: addr.adminArea
                                val street = addr.thoroughfare
                                val countryCode = addr.countryCode

                                val cityWithCountry = when {
                                    !city.isNullOrBlank() && !countryCode.isNullOrBlank() -> "$city ($countryCode)"
                                    !city.isNullOrBlank() -> city
                                    !countryCode.isNullOrBlank() -> "($countryCode)"
                                    else -> ""
                                }

                                placeName = when {
                                    !street.isNullOrBlank() && cityWithCountry.isNotBlank() -> "$street\n$cityWithCountry"
                                    !street.isNullOrBlank() -> street
                                    cityWithCountry.isNotBlank() -> cityWithCountry
                                    else -> addr.getAddressLine(0) ?: ""
                                }

                                if (placeName.isNotBlank()) {
                                    db.savePlace(lat, lon, placeName)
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
                }

                if (placeName.isNotBlank()) {
                    prefs.edit()
                        .putFloat(KEY_LAST_GEO_LAT, lat.toFloat())
                        .putFloat(KEY_LAST_GEO_LON, lon.toFloat())
                        .putString(KEY_LAST_GEO_NAME, placeName)
                        .apply()
                }

                val updatedViews = RemoteViews(context.packageName, R.layout.widget_layout)
                if (isOffline && placeName.isEmpty()) {
                    updatedViews.setViewVisibility(R.id.icon_no_wifi, View.VISIBLE)
                    updatedViews.setTextViewText(R.id.txt_location, "")
                } else {
                    updatedViews.setViewVisibility(R.id.icon_no_wifi, View.GONE)
                    updatedViews.setTextViewText(R.id.txt_location, placeName)
                }
                manager.partiallyUpdateAppWidget(ids, updatedViews)
            } finally {
                isGeocodingRunning = false
            }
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
        val triggerAt = System.currentTimeMillis() + 10_000L
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
        } else {
            alarmManager.set(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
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

    private fun getCardinalDirection(bearing: Float): String {
        val directions = arrayOf("S", "SV", "V", "JV", "J", "JZ", "Z", "SZ")
        val index = Math.round(((bearing % 360) / 45.0)).toInt() % 8
        return directions[if (index < 0) index + 8 else index]
    }
}
