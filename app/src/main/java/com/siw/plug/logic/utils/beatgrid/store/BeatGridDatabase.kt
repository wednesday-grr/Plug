package com.siw.plug.logic.utils.beatgrid.store

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.Upsert
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import android.content.Context
import com.siw.plug.logic.utils.beatgrid.BeatGridAnalysis
import com.siw.plug.logic.utils.beatgrid.GridMode
import com.siw.plug.logic.utils.beatgrid.TempoRelation
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * One cached beat-grid analysis. [audioId] identifies the library item; [fileHash] fingerprints the
 * file content so an edited or replaced file is re-analysed, and [analyzerVersion] invalidates the
 * cache when the algorithm changes. Beat positions are packed into a float64 blob.
 */
@Entity(tableName = "beat_grids", indices = [Index("fileHash")])
data class BeatGridEntity(
    @PrimaryKey val audioId: String,
    val fileHash: String,
    val analyzerVersion: Int,
    val hasRhythm: Boolean,
    val rawBpm: Double,
    val bpm: Double,
    val tempoRelation: TempoRelation,
    val tempoConfidence: Float,
    val barBeats: Int,
    val firstBeatMs: Double,
    val firstDownbeatMs: Double,
    val downbeatConfidence: Float,
    val gridMode: GridMode,
    val gridResidualMs: Double,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val beatsMs: DoubleArray,
    val phraseBeats: Int,
    val introEndMs: Double?,
    val outroStartMs: Double?,
    val integratedLufs: Double?,
    val durationMs: Long,
    val analyzedAtMs: Long,
    @ColumnInfo(defaultValue = "0") val isManualOverride: Boolean = false,
) {
    fun toAnalysis() = BeatGridAnalysis(
        hasRhythm, rawBpm, bpm, tempoRelation, tempoConfidence, barBeats, firstBeatMs, firstDownbeatMs,
        downbeatConfidence, gridMode, gridResidualMs, beatsMs, phraseBeats, introEndMs, outroStartMs,
        integratedLufs, durationMs, analyzerVersion, isManualOverride,
    )

    override fun equals(other: Any?) = other is BeatGridEntity && audioId == other.audioId &&
        fileHash == other.fileHash && analyzerVersion == other.analyzerVersion && beatsMs.contentEquals(other.beatsMs)

    override fun hashCode() = 31 * audioId.hashCode() + fileHash.hashCode()

    companion object {
        fun from(audioId: String, fileHash: String, analysis: BeatGridAnalysis, nowMs: Long) = BeatGridEntity(
            audioId, fileHash, analysis.analyzerVersion, analysis.hasRhythm, analysis.rawBpm, analysis.bpm,
            analysis.tempoRelation, analysis.tempoConfidence, analysis.barBeats, analysis.firstBeatMs,
            analysis.firstDownbeatMs, analysis.downbeatConfidence, analysis.gridMode, analysis.gridResidualMs,
            analysis.beatsMs, analysis.phraseBeats, analysis.introEndMs, analysis.outroStartMs,
            analysis.integratedLufs, analysis.durationMs, nowMs, analysis.isManualOverride,
        )
    }
}

class BeatGridConverters {
    @TypeConverter
    fun doublesToBlob(values: DoubleArray): ByteArray {
        val buffer = ByteBuffer.allocate(values.size * Double.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        buffer.asDoubleBuffer().put(values)
        return buffer.array()
    }

    @TypeConverter
    fun blobToDoubles(blob: ByteArray): DoubleArray {
        val out = DoubleArray(blob.size / Double.SIZE_BYTES)
        ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN).asDoubleBuffer().get(out)
        return out
    }

    @TypeConverter fun tempoRelationToString(value: TempoRelation): String = value.name
    @TypeConverter fun stringToTempoRelation(value: String): TempoRelation = TempoRelation.valueOf(value)
    @TypeConverter fun gridModeToString(value: GridMode): String = value.name
    @TypeConverter fun stringToGridMode(value: String): GridMode = GridMode.valueOf(value)
}

@Dao
abstract class BeatGridDao {
    @Query("SELECT * FROM beat_grids WHERE audioId = :audioId")
    abstract suspend fun find(audioId: String): BeatGridEntity?

    @Query("SELECT * FROM beat_grids WHERE audioId = :audioId AND isManualOverride = 1")
    abstract suspend fun findManual(audioId: String): BeatGridEntity?

    /** Hit only when the file content and algorithm version both still match. */
    @Query("SELECT * FROM beat_grids WHERE audioId = :audioId AND fileHash = :fileHash AND analyzerVersion = :version")
    abstract suspend fun findValid(audioId: String, fileHash: String, version: Int): BeatGridEntity?

    /** Same file content under a different audioId (moved or duplicated file); manual edits are never cloned. */
    @Query(
        "SELECT * FROM beat_grids WHERE fileHash = :fileHash AND analyzerVersion = :version " +
            "AND isManualOverride = 0 LIMIT 1"
    )
    abstract suspend fun findByHash(fileHash: String, version: Int): BeatGridEntity?

    @Upsert
    abstract suspend fun upsert(entity: BeatGridEntity)

    /** Writes an automatic result unless a manual override exists. Returns the row that is now authoritative. */
    @Transaction
    open suspend fun saveAutomatic(entity: BeatGridEntity): BeatGridEntity {
        findManual(entity.audioId)?.let { return it }
        upsert(entity.copy(isManualOverride = false))
        return entity
    }

    @Query("DELETE FROM beat_grids WHERE audioId = :audioId")
    abstract suspend fun delete(audioId: String)

    @Query("DELETE FROM beat_grids")
    abstract suspend fun clear()

    @Query("SELECT COUNT(*) FROM beat_grids")
    abstract suspend fun count(): Int
}

@Database(entities = [BeatGridEntity::class], version = 2, exportSchema = false)
@TypeConverters(BeatGridConverters::class)
abstract class BeatGridDatabase : RoomDatabase() {
    abstract fun dao(): BeatGridDao

    companion object {
        @Volatile private var instance: BeatGridDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE beat_grids ADD COLUMN isManualOverride INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun get(context: Context): BeatGridDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, BeatGridDatabase::class.java, "beat_grids.db")
                .addMigrations(MIGRATION_1_2)
                .fallbackToDestructiveMigration(true)
                .build().also { instance = it }
        }

        fun inMemory(context: Context): BeatGridDatabase =
            Room.inMemoryDatabaseBuilder(context, BeatGridDatabase::class.java).build()
    }
}
