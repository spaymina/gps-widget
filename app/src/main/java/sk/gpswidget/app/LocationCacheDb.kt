package sk.gpswidget.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.location.Location
import android.os.Environment
import java.io.File

class LocationCacheDb(context: Context) : SQLiteOpenHelper(
    context, getDbPath(context), null, 2 // Verzia 2 kvôli indexu na súradnice
) {
    companion object {
        fun getStorageFolder(context: Context): File {
            val folder = File(Environment.getExternalStorageDirectory(), "GPS-DB-MAI")
            if (!folder.exists()) {
                folder.mkdirs()
            }
            // Ak sa zložku podarilo vytvoriť a dá sa do nej zapisovať, použijeme ju
            return if (folder.exists() && folder.canWrite()) {
                folder
            } else {
                // Záložná cesta, ak ešte nebolo udelené povolenie na úložisko
                context.getExternalFilesDir(null) ?: context.filesDir
            }
        }

        private fun getDbPath(context: Context): String {
            return File(getStorageFolder(context), "gps_cache.db").absolutePath
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE places (id INTEGER PRIMARY KEY AUTOINCREMENT, lat REAL, lon REAL, name TEXT)")
        // Index pre výrazné zrýchlenie vyhľadávania podľa súradníc
        db.execSQL("CREATE INDEX idx_coords ON places(lat, lon)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_coords ON places(lat, lon)")
        }
    }

    fun savePlace(lat: Double, lon: Double, name: String) {
        // Ak už v okruhu 40m máme uložený presne tento istý názov, neukladáme duplicitu
        if (findNearest(lat, lon, 40f) == name) return

        val cv = ContentValues().apply {
            put("lat", lat)
            put("lon", lon)
            put("name", name)
        }
        writableDatabase.insert("places", null, cv)
    }

    fun findNearest(currentLat: Double, currentLon: Double, maxMeters: Float = 100f): String? {
        // Rýchly štvorcový filter cca +- 500 metrov (1 stupeň je cca 111 km)
        val delta = 0.005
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
        var bestName: String? = null
        var bestDist = maxMeters
        val results = FloatArray(1)

        cursor.use {
            while (it.moveToNext()) {
                Location.distanceBetween(currentLat, currentLon, it.getDouble(0), it.getDouble(1), results)
                if (results[0] <= bestDist) {
                    bestDist = results[0]
                    bestName = it.getString(2)
                }
            }
        }
        return bestName
    }

    /**
     * Načíta súbor import.txt z priečinka GPS-DB-MAI.
     * Ak bod v okruhu 30m existuje, aktualizuje ho; inak pridá nový.
     */
    fun importFromTextFile(context: Context): String {
        val folder = getStorageFolder(context)
        val file = File(folder, "import.txt")

        // Ak súbor neexistuje, vytvoríme šablónu, aby si ju mohla ľahko upraviť
        if (!file.exists()) {
            file.writeText(
                "# Formát: sirka;dlzka;Ulica|Mesto (STAT)\n" +
                "# Riadky začínajúce # sa ignorujú\n" +
                "48.148598;17.107748;Hlavné námestie|Bratislava (SK)\n"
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
                    // Znak '|' nahradíme za nový riadok, aby to sedelo s formátom widgetu
                    val newName = parts[2].trim().replace("|", "\n")

                    if (lat != null && lon != null && newName.isNotEmpty()) {
                        val existingId = findPlaceIdWithin(db, lat, lon, 30f)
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

        return "Import hotový!\nPridaných: $added | Upravených: $updated\nCesta: ${file.absolutePath}"
    }

    /**
     * Vyexportuje celú databázu do súboru export.txt v priečinku GPS-DB-MAI.
     */
    fun exportToTextFile(context: Context): String {
        val folder = getStorageFolder(context)
        val file = File(folder, "export.txt")

        val cursor = readableDatabase.rawQuery("SELECT lat, lon, name FROM places ORDER BY id ASC", null)
        val lines = mutableListOf<String>()
        lines.add("# Export z databázy (Formát: sirka;dlzka;Ulica|Mesto)")

        cursor.use {
            while (it.moveToNext()) {
                val lat = it.getDouble(0)
                val lon = it.getDouble(1)
                // Zalomenie riadku zmeníme späť na '|', aby sa dal súbor hneď použiť na import
                val name = it.getString(2).replace("\n", "|")
                lines.add("$lat;$lon;$name")
            }
        }

        file.writeText(lines.joinToString("\n"), Charsets.UTF_8)
        return "Export hotový (${lines.size - 1} záznamov):\n${file.absolutePath}"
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
