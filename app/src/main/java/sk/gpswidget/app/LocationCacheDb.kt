package sk.gpswidget.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.location.Location
import android.os.Environment
import java.io.File

class LocationCacheDb(context: Context) : SQLiteOpenHelper(
    context,
    getDbPath(context),
    null,
    1
) {
    companion object {
        private fun getDbPath(context: Context): String {
            val folder = File(Environment.getExternalStorageDirectory(), "GPS-DB-MAI")
            if (!folder.exists()) {
                folder.mkdirs()
            }
            // Ak sa zložku podarilo vytvoriť a dá sa do nej zapisovať, použijeme ju
            return if (folder.exists() && folder.canWrite()) {
                File(folder, "gps_cache.db").absolutePath
            } else {
                // Záložná cesta, ak ešte nebolo udelené povolenie na úložisko
                File(context.getExternalFilesDir(null), "gps_cache.db").absolutePath
            }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE places (id INTEGER PRIMARY KEY AUTOINCREMENT, lat REAL, lon REAL, name TEXT)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun savePlace(lat: Double, lon: Double, name: String) {
        // Ak už v okruhu 20m máme uložený presne tento istý názov, neukladáme duplicitu
        if (findNearest(lat, lon, 20f) == name) return

        val cv = ContentValues().apply {
            put("lat", lat)
            put("lon", lon)
            put("name", name)
        }
        writableDatabase.insert("places", null, cv)
    }

    fun findNearest(currentLat: Double, currentLon: Double, maxMeters: Float = 350f): String? {
        val cursor = readableDatabase.rawQuery("SELECT lat, lon, name FROM places", null)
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
}
