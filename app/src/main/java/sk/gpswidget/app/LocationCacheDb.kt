package sk.gpswidget.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.location.Location
import android.os.Environment
import android.os.Process
import java.io.File

class LocationCacheDb(context: Context) : SQLiteOpenHelper(
    context, getDbPath(context), null, 3
) {
    companion object {
        fun fixFolderOwnershipWithRoot() {
            try {
                val uid = Process.myUid()
                val cmd = "chown -R $uid:$uid /data/media/0/Documents/GPS-DB-MAI 2>/dev/null; " +
                          "chmod -R 775 /data/media/0/Documents/GPS-DB-MAI 2>/dev/null; " +
                          "restorecon -RF /data/media/0/Documents/GPS-DB-MAI 2>/dev/null"
                val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
                p.waitFor()
            } catch (_: Exception) {
            }
        }

        fun getStorageFolder(context: Context): File {
            val documents = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            if (!documents.exists()) {
                documents.mkdirs()
            }
            val folder = File(documents, "GPS-DB-MAI")
            if (!folder.exists()) {
                folder.mkdirs()
            }

            val legacyDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val legacyFolder = File(legacyDownloads, "GPS-DB-MAI")
            if (legacyFolder.exists()) {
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

            val testImport = File(folder, "import.txt")
            val testDb = File(folder, "gps_cache.db")
            if ((testImport.exists() && !testImport.canRead()) || (testDb.exists() && !testDb.canWrite())) {
                fixFolderOwnershipWithRoot()
            }

            return folder
        }

        private fun getDbPath(context: Context): String {
            return File(getStorageFolder(context), "gps_cache.db").absolutePath
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE places (id INTEGER PRIMARY KEY AUTOINCREMENT, lat REAL, lon REAL, name TEXT, altitude INTEGER)")
        db.execSQL("CREATE INDEX idx_coords ON places(lat, lon)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_coords ON places(lat, lon)")
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE places ADD COLUMN altitude INTEGER")
        }
    }
    
    fun savePlace(lat: Double, lon: Double, name: String) {
        if (name.contains("Cesta bez názvu", ignoreCase = true) ||
            name.contains("Unnamed Road", ignoreCase = true) ||
            name.contains("Nepomenovaná cesta", ignoreCase = true)) return
        val db = writableDatabase
        val existingId = findPlaceIdWithin(db, lat, lon, 15f)
        if (existingId != null) {
            val cv = ContentValues().apply { put("name", name) }
            db.update("places", cv, "id = ?", arrayOf(existingId.toString()))
            return
        }

        val cv = ContentValues().apply {
            put("lat", lat)
            put("lon", lon)
            put("name", name)
        }
        db.insert("places", null, cv)
    }

    fun cleanUnnamedRoads() {
        val db = writableDatabase
        val invalidPatterns = listOf("Cesta bez názvu", "Unnamed Road", "Nepomenovaná cesta")

        val cursor = db.rawQuery(
            "SELECT id, name, altitude FROM places WHERE name LIKE ? OR name LIKE ? OR name LIKE ?",
            arrayOf("%Cesta bez názvu%", "%Unnamed Road%", "%Nepomenovaná cesta%")
        )

        val toDelete = mutableListOf<Long>()
        val toUpdate = mutableListOf<Pair<Long, String>>()

        cursor.use {
            while (it.moveToNext()) {
                val id = it.getLong(0)
                val name = it.getString(1) ?: ""
                val hasAltitude = !it.isNull(2)

                val cleanedLines = name.lines().filter { line ->
                    val trimmed = line.trim()
                    trimmed.isNotEmpty() && invalidPatterns.none { pattern -> trimmed.equals(pattern, ignoreCase = true) }
                }
                val newName = cleanedLines.joinToString("\n")

                if (newName.isEmpty() && !hasAltitude) {
                    toDelete.add(id)
                } else if (newName != name) {
                    toUpdate.add(Pair(id, newName))
                }
            }
        }

        if (toDelete.isEmpty() && toUpdate.isEmpty()) return

        db.beginTransaction()
        try {
            for (id in toDelete) {
                db.delete("places", "id = ?", arrayOf(id.toString()))
            }
            for ((id, newName) in toUpdate) {
                val cv = ContentValues().apply { put("name", newName) }
                db.update("places", cv, "id = ?", arrayOf(id.toString()))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun saveAltitude(lat: Double, lon: Double, altitude: Int) {
        val db = writableDatabase
        val existingId = findPlaceIdWithin(db, lat, lon, 30f)
        if (existingId != null) {
            val cv = ContentValues().apply { put("altitude", altitude) }
            db.update("places", cv, "id = ?", arrayOf(existingId.toString()))
        } else {
            val cv = ContentValues().apply {
                put("lat", lat)
                put("lon", lon)
                put("name", "")
                put("altitude", altitude)
            }
            db.insert("places", null, cv)
        }
    }
    fun findNearest(currentLat: Double, currentLon: Double, maxMeters: Float = 35f): String? {
        val delta = 0.0035
        val args = arrayOf(
            (currentLat - delta).toString(),
            (currentLat + delta).toString(),
            (currentLon - delta).toString(),
            (currentLon + delta).toString()
        )

        val query = """
            SELECT lat, lon, name FROM places 
            WHERE name IS NOT NULL AND name != ''
            AND lat BETWEEN ? AND ? 
            AND lon BETWEEN ? AND ?
        """.trimIndent()

        val cursor = readableDatabase.rawQuery(query, args)
        var exactName: String? = null
        var bestExactDist = maxMeters

        var fallbackName: String? = null
        var bestFallbackDist = 250f

        val results = FloatArray(1)

        cursor.use {
            while (it.moveToNext()) {
                Location.distanceBetween(currentLat, currentLon, it.getDouble(0), it.getDouble(1), results)
                val dist = results[0]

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

    fun findNearestAltitude(currentLat: Double, currentLon: Double, maxMeters: Float = 35f): Int? {
        val delta = 0.001
        val args = arrayOf(
            (currentLat - delta).toString(),
            (currentLat + delta).toString(),
            (currentLon - delta).toString(),
            (currentLon + delta).toString()
        )

        val query = """
            SELECT lat, lon, altitude FROM places 
            WHERE altitude IS NOT NULL 
            AND lat BETWEEN ? AND ? 
            AND lon BETWEEN ? AND ?
        """.trimIndent()

        val cursor = readableDatabase.rawQuery(query, args)
        var bestAlt: Int? = null
        var bestDist = maxMeters
        val results = FloatArray(1)

        cursor.use {
            while (it.moveToNext()) {
                Location.distanceBetween(currentLat, currentLon, it.getDouble(0), it.getDouble(1), results)
                val dist = results[0]
                if (dist <= bestDist) {
                    bestDist = dist
                    bestAlt = it.getInt(2)
                }
            }
        }
        return bestAlt
    }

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
            fixFolderOwnershipWithRoot()
        }

        if (!file.exists()) {
            file.writeText(
                "# Formát: sirka;dlzka;Ulica|Obec\n" +
                "# Riadky začínajúce # sa ignorujú\n" +
                "48.148598;17.107748;Hlavné námestie|Bratislava\n"
            )
            return "Vytvorený vzorový súbor:\n${file.absolutePath}\n\nUprav ho a klikni znova."
        }

        val lines = try {
            file.readLines(Charsets.UTF_8)
        } catch (_: Exception) {
            fixFolderOwnershipWithRoot()
            file.readLines(Charsets.UTF_8)
        }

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
                    val alt = if (parts.size >= 4) parts[3].trim().toIntOrNull() else null

                    if (lat != null && lon != null && newName.isNotEmpty()) {
                        val existingId = findPlaceIdWithin(db, lat, lon, 15f)
                        val cv = ContentValues().apply {
                            put("lat", lat)
                            put("lon", lon)
                            put("name", newName)
                            if (alt != null) put("altitude", alt)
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
