package com.mehar.monitor.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** Last known devices, so the dashboard opens at once and also without internet. */
@Entity(tableName = "devices") data class DeviceRow(@PrimaryKey val id: String, val position: Int, val body: String)
/** Places recorded while the monitored phone had no internet. */
@Entity(tableName = "places") data class PlaceRow(@PrimaryKey val at: Long, val lat: Double, val lng: Double, val accuracy: Float)
/** Photos and recordings the parent saved on this phone. */
@Entity(tableName = "media") data class MediaRow(@PrimaryKey(autoGenerate = true) val id: Long = 0, val uri: String, val kind: String, val name: String, val deviceName: String, val bytes: Long, val durationMs: Long, val at: Long)

@Dao interface MonitorDao {
    @Query("select * from devices order by position") fun devices(): Flow<List<DeviceRow>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putDevices(rows: List<DeviceRow>)
    @Query("delete from devices") suspend fun clearDevices()
    @Transaction suspend fun replaceDevices(rows: List<DeviceRow>) { clearDevices(); putDevices(rows) }

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun addPlace(p: PlaceRow)
    @Query("select * from places order by at limit 300") suspend fun oldestPlaces(): List<PlaceRow>
    @Query("delete from places where at <= :upTo") suspend fun dropPlaces(upTo: Long)
    @Query("delete from places") suspend fun clearPlaces()

    @Query("select * from media where kind in (:kinds) order by at desc") fun media(kinds: List<String>): Flow<List<MediaRow>>
    @Insert suspend fun addMedia(m: MediaRow): Long
    @Query("delete from media where id = :id") suspend fun dropMedia(id: Long)
}

@Database(entities = [DeviceRow::class, PlaceRow::class, MediaRow::class], version = 1, exportSchema = false)
abstract class MonitorDb : RoomDatabase() {
    abstract fun dao(): MonitorDao
    companion object { fun open(c: Context) = Room.databaseBuilder(c, MonitorDb::class.java, "monitor.db").build() }
}
