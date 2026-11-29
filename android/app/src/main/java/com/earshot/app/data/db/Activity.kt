package com.earshot.app.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Row 35 (v16, D1): one line of the activity log, something Earshot did without a tap (a rule queued
 * or skipped an episode, tidy-up archived, a download failed or was deleted, sync changed a played
 * state, the catch-up drip, the muted-playback guard ...). This phone only, not synced.
 *
 * [kind] is one of [com.earshot.app.data.ActivityLog.Kind]'s keys, [text] the line shown and [detail]
 * an optional second line (episode titles of a batch). [episodeIds] is comma-separated. [undo] is what
 * Undo needs (JSON, see [com.earshot.app.data.ActivityLog.Undo]); null when the line can't be undone.
 * [undoneAt] is when it was undone (ms; 0 = not undone).
 */
@Entity(tableName = "activity", indices = [Index("at")])
data class ActivityEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long,
    val kind: String,
    val text: String,
    val detail: String? = null,
    val episodeIds: String = "",
    val undo: String? = null,
    val undoneAt: Long = 0,
)

@Dao
interface ActivityDao {
    @Insert
    suspend fun insert(entry: ActivityEntry): Long

    @Query("SELECT * FROM activity WHERE id = :id")
    suspend fun get(id: Long): ActivityEntry?

    /** Newest first. */
    @Query("SELECT * FROM activity ORDER BY at DESC, id DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<ActivityEntry>>

    @Query("UPDATE activity SET undoneAt = :at WHERE id = :id AND undoneAt = 0")
    suspend fun markUndone(id: Long, at: Long): Int

    @Query("DELETE FROM activity WHERE at < :before")
    suspend fun deleteBefore(before: Long): Int
}
