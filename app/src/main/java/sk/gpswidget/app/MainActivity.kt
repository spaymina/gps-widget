package sk.gpswidget.app

import android.Manifest
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }

        val info = TextView(this).apply {
            text = "1. Povoľ prístup k polohe a úložisku.\n2. Pridaj widget 'Auto GPS Widget' na plochu rádia."
            textSize = 18f
            setPadding(0, 0, 0, 24)
        }

        val btnPerm = Button(this).apply {
            text = "Povoliť GPS, úložisko a aktualizovať widget"
            setOnClickListener {
                requestPermissionsIfNeeded()
                triggerWidgetUpdate()
            }
        }

        val btnImport = Button(this).apply {
            text = "Importovať / aktualizovať ulice z import.txt"
            setOnClickListener {
                runImport()
            }
        }

        val btnExport = Button(this).apply {
            text = "Exportovať databázu do export.txt"
            setOnClickListener {
                runExport()
            }
        }

        statusText = TextView(this).apply {
            text = ""
            textSize = 15f
            setPadding(0, 32, 0, 0)
        }

        layout.addView(info)
        layout.addView(btnPerm)
        layout.addView(btnImport)
        layout.addView(btnExport)
        layout.addView(statusText)
        setContentView(layout)

        requestPermissionsIfNeeded()
    }

    private fun runImport() {
        val db = LocationCacheDb(this)
        try {
            val resultMessage = db.importFromTextFile(this)
            statusText.text = resultMessage
            getSharedPreferences(GpsWidgetProvider.PREFS_NAME, MODE_PRIVATE)
                .edit()
                .remove(GpsWidgetProvider.KEY_LAST_GEO_NAME)
                .apply()
            triggerWidgetUpdate()
        } catch (e: Exception) {
            statusText.text = "Chyba pri importe: ${e.message}"
        } finally {
            db.close()
        }
    }

    private fun runExport() {
        val db = LocationCacheDb(this)
        try {
            statusText.text = db.exportToTextFile(this)
        } catch (e: Exception) {
            statusText.text = "Chyba pri exporte: ${e.message}"
        } finally {
            db.close()
        }
    }

    private fun requestPermissionsIfNeeded() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )

        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val missing = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isNotEmpty()) {
                requestPermissions(missing.toTypedArray(), 101)
                return
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 102)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        }
    }

    private fun triggerWidgetUpdate() {
        val intent = Intent(this, GpsWidgetProvider::class.java).apply {
            action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
            val ids = AppWidgetManager.getInstance(application).getAppWidgetIds(
                ComponentName(application, GpsWidgetProvider::class.java)
            )
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
        }
        sendBroadcast(intent)
    }
}
