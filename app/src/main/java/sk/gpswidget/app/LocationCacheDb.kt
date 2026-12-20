package sk.gpswidget.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.location.Location
import android.os.Environment
import java.io.File

class LocationCacheDb(context: Context) : SQLiteOpenHelper(
    context, getDbPath(context), null, 2 // Zvýšená verzia DB na 2 kvôli indexu
) {
    companion object {
        private fun getDbPath(context: Context): String {
            val folder = File(Environment.getExternalStorageDirectory(), "GPS-DB-MAI")
            if (!folder.exists()) {
                folder.mkdirs()
            }
            return if (folder.exists() && folder.canWrite()) {
                File(folder, "gps_cache.db").absolutePath
            } else {
                File(context.getExternalFilesDir(null), "gps_cache.db").absolutePath
            }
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
     * Pomocná metóda na rýchle vloženie zoznamu vlastných bodov naraz.
     * Príklad použitia: db.importPlaces(listOf(Triple(48.148, 17.107, "Hlavná ulica")))
     */
    fun importPlaces(places: List<Triple<Double, Double, String>>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((lat, lon, name) in places) {
                val cv = ContentValues().apply {
                    put("lat", lat)
                    put("lon", lon)
                    put("name", name)
                }
                db.insert("places", null, cv)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}
