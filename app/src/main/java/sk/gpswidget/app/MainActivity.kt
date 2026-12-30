package sk.gpswidget.app

import android.Manifest
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(48, 48, 48, 48)
        }

        val title = TextView(this).apply {
            text = "AUTO GPS WIDGET"
            textSize = 20f
            setTextColor(Color.parseColor("#F8FAFC"))
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.08f
            setPadding(0, 0, 0, 12)
        }

        val info = TextView(this).apply {
            text = "1. Povoľ prístup k polohe, úložisku a rootu.\n2. Pridaj widget na plochu autorádia.\n3. Zmeny v Documents/GPS-DB-MAI/import.txt sa načítajú automaticky."
            textSize = 14f
            setTextColor(Color.parseColor("#94A3B8"))
            setLineSpacing(6f, 1.0f)
            setPadding(0, 0, 0, 36)
        }

        val btnPerm = createMinimalButton("POVOLIŤ GPS, ÚLOŽISKO A ROOT", isPrimary = true).apply {
            setOnClickListener {
                requestPermissionsIfNeeded()
                requestRootIfNeeded()
                triggerWidgetUpdate()
            }
        }

        val btnImport = createMinimalButton("MANUÁLNE NAČÍTAŤ IMPORT.TXT", isPrimary = false).apply {
            setOnClickListener {
                runImport()
            }
        }

        statusText = TextView(this).apply {
            text = "Cesta: Documents/GPS-DB-MAI/import.txt"
            textSize = 13f
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding(0, 24, 0, 0)
        }

        layout.addView(title)
        layout.addView(info)
        layout.addView(btnPerm)
        layout.addView(btnImport)
        layout.addView(statusText)
        setContentView(layout)

        requestPermissionsIfNeeded()
        requestRootIfNeeded()
    }

    private fun requestRootIfNeeded() {
        thread {
            val granted = try {
                val p = Runtime.getRuntime().exec("su")
                p.outputStream.use { os ->
                    os.write("id\nexit\n".toByteArray())
                    os.flush()
                }
                p.waitFor() == 0
            } catch (_: Exception) {
                false
            }
            runOnUiThread {
                val rootState = if (granted) "ROOT: Povolený" else "ROOT: Zamietnutý"
                statusText.text = "Cesta: Documents/GPS-DB-MAI/import.txt • $rootState"
            }
        }
    }

    private fun createMinimalButton(label: String, isPrimary: Boolean): Button {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 8f
            if (isPrimary) {
                setColor(Color.parseColor("#2563EB"))
                setStroke(2, Color.parseColor("#3B82F6"))
            } else {
                setColor(Color.parseColor("#1E293B"))
                setStroke(2, Color.parseColor("#334155"))
            }
        }

        return Button(this).apply {
            text = label
            textSize = 14f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.05f
            gravity = Gravity.CENTER
            background = bg
            isAllCaps = true
            setPadding(32, 28, 32, 28)

            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = 20
            }
            layoutParams = params
        }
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
