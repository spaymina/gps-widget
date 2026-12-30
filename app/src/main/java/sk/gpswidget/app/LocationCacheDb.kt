package sk.gpswidget.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.location.Location
import android.os.Environment
import java.io.File

    companion object {
        fun getStorageFolder(context: Context): File {
            val documents = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            val folder = File(documents, "GPS-DB-MAI")
            if (!folder.exists()) {
                folder.mkdirs()
            }

            // Automatické prenesenie existujúcej databázy zo starého Download/GPS-DB-MAI do Documents/GPS-DB-MAI
            val legacyDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val legacyFolder = File(legacyDownloads, "GPS-DB-MAI")
            if (legacyFolder.exists() && folder.exists() && folder.canWrite()) {
                for (fileName in listOf("gps_cache.db", "gps_cache.db-wal", "gps_cache.db-shm", "import.txt")) {
                    val src = File(legacyFolder, fileName)
                    val dst = File(folder, fileName)
                    if (src.exists() && !dst.exists()) {
                        try {
                            src.copyTo(dst, overwrite = false)
                        } catch (_: Exception) {
                        }
                    }
                }
            }

            return if (folder.exists() && folder.canWrite()) {
                folder
            } else {
                context.getExternalFilesDir(null) ?: context.filesDir
            }
        }

        private fun getDbPath(context: Context): String {
            return File(getStorageFolder(context), "gps_cache.db").absolutePath
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE places (id INTEGER PRIMARY KEY AUTOINCREMENT, lat REAL, lon REAL, name TEXT)")
        db.execSQL("CREATE INDEX idx_coords ON places(lat, lon)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_coords ON places(lat, lon)")
        }
    }

    fun savePlace(lat: Double, lon: Double, name: String) {
        if (findNearest(lat, lon, 15f) == name) return

        val cv = ContentValues().apply {
            put("lat", lat)
            put("lon", lon)
            put("name", name)
        }
        writableDatabase.insert("places", null, cv)
    }

    fun findNearest(currentLat: Double, currentLon: Double, maxMeters: Float = 35f): String? {
        // Štvorcový filter cca +- 350 metrov, aby zachytil aj záchranný 250m okruh
        val delta = 0.0035
        val args = arrayOf(
            (currentLat - delta).toString(),
            (currentLat + delta).toString(),
            (currentLon - delta).toString(),
            (currentLon + delta).toString()
        )

        val query = """
            SELECT lat, lon, name FROM places 
            WHERE lat BETWEEN ? AND ? 
            AND lon BETWEEN ? AND ?
        """.trimIndent()

        val cursor = readableDatabase.rawQuery(query, args)
        var exactName: String? = null
        var bestExactDist = maxMeters // 1. stupeň: presný zásah (35 m)

        var fallbackName: String? = null
        var bestFallbackDist = 250f // 2. stupeň: záchranný okruh (250 m)

        val results = FloatArray(1)

        cursor.use {
            while (it.moveToNext()) {
                Location.distanceBetween(currentLat, currentLon, it.getDouble(0), it.getDouble(1), results)
                val dist = results.first()

                if (dist <= bestExactDist) {
                    bestExactDist = dist
                    exactName = it.getString(2)
                } else if (dist <= bestFallbackDist) {
                    bestFallbackDist = dist
                    fallbackName = it.getString(2)
                }
            }
        }
        return exactName ?: fallbackName
    }

    /**
     * Skontroluje, či bol súbor import.txt zmenený. Ak áno, automaticky ho načíta.
     */
    fun autoImportIfChanged(context: Context): Boolean {
        val file = File(getStorageFolder(context), "import.txt")
        if (!file.exists()) return false

        val prefs = context.getSharedPreferences(GpsWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE)
        val lastImportedTime = prefs.getLong("last_import_timestamp", 0L)
        val currentModifiedTime = file.lastModified()

        if (currentModifiedTime > lastImportedTime) {
            importFromTextFile(context)
            prefs.edit()
                .putLong("last_import_timestamp", currentModifiedTime)
                .remove(GpsWidgetProvider.KEY_LAST_GEO_NAME)
                .apply()
            return true
        }
        return false
    }

    fun importFromTextFile(context: Context): String {
        val folder = getStorageFolder(context)
        val file = File(folder, "import.txt")

        if (!file.exists()) {
            file.writeText(
                "# Formát: sirka;dlzka;Ulica|Obec\n" +
                "# Riadky začínajúce # sa ignorujú\n" +
                "48.148598;17.107748;Hlavné námestie|Bratislava\n"
            )
            return "Vytvorený vzorový súbor:\n${file.absolutePath}\n\nUprav ho a klikni znova."
        }

        val lines = file.readLines(Charsets.UTF_8)
        var added = 0
        var updated = 0

        val db = writableDatabase
        db.beginTransaction()
        try {
            for (rawLine in lines) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue

                val parts = line.split(";")
                if (parts.size >= 3) {
                    val lat = parts[0].trim().replace(",", ".").toDoubleOrNull()
                    val lon = parts[1].trim().replace(",", ".").toDoubleOrNull()
                    val newName = parts[2].trim().replace("|", "\n")

                    if (lat != null && lon != null && newName.isNotEmpty()) {
                        val existingId = findPlaceIdWithin(db, lat, lon, 15f)
                        val cv = ContentValues().apply {
                            put("lat", lat)
                            put("lon", lon)
                            put("name", newName)
                        }

                        if (existingId != null) {
                            db.update("places", cv, "id = ?", arrayOf(existingId.toString()))
                            updated++
                        } else {
                            db.insert("places", null, cv)
                            added++
                        }
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        // Uložíme čas poslednej úpravy, aby ho auto-import nenačítaval znova
        context.getSharedPreferences(GpsWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong("last_import_timestamp", file.lastModified())
            .apply()

        return "Import hotový • Pridaných: $added | Upravených: $updated\n${file.absolutePath}"
    }

    private fun findPlaceIdWithin(db: SQLiteDatabase, lat: Double, lon: Double, maxMeters: Float): Long? {
        val delta = 0.001
        val cursor = db.rawQuery(
            "SELECT id, lat, lon FROM places WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?",
            arrayOf(
                (lat - delta).toString(), (lat + delta).toString(),
                (lon - delta).toString(), (lon + delta).toString()
            )
        )
        var bestId: Long? = null
        var bestDist = maxMeters
        val res = FloatArray(1)

        cursor.use {
            while (it.moveToNext()) {
                Location.distanceBetween(lat, lon, it.getDouble(1), it.getDouble(2), res)
                if (res[0] <= bestDist) {
                    bestDist = res[0]
                    bestId = it.getLong(0)
                }
            }
        }
        return bestId
    }
}
