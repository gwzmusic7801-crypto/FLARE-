package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface TaskQueueDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPendingIgnore(items: List<PendingUsername>)

    @Transaction
    suspend fun insertUsernames(usernames: List<String>) {
        val now = System.currentTimeMillis()
        val entities = usernames
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
            .map { PendingUsername(username = it, addedAt = now, status = QueueStatus.PENDING) }
        if (entities.isNotEmpty()) {
            insertPendingIgnore(entities)
        }
    }

    @Query("SELECT * FROM pending_username WHERE status = 'PENDING' ORDER BY added_at ASC, id ASC LIMIT :limit")
    suspend fun nextPending(limit: Int): List<PendingUsername>

    @Query("UPDATE pending_username SET status = 'FOLLOWED', attempts = attempts + 1, last_error = NULL WHERE username = :username")
    suspend fun markPendingFollowed(username: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSelfFollowed(entry: SelfFollowed)

    @Transaction
    suspend fun markFollowed(username: String, uid: String) {
        val clean = username.trim().lowercase()
        markPendingFollowed(clean)
        upsertSelfFollowed(
            SelfFollowed(
                username = clean,
                uid = uid,
                followedAt = System.currentTimeMillis(),
                unfollowedAt = null,
            )
        )
    }

    @Query("UPDATE pending_username SET status = 'FAILED', attempts = attempts + 1, last_error = :reason WHERE username = :username")
    suspend fun markFailed(username: String, reason: String)

    @Query("SELECT * FROM self_followed WHERE unfollowed_at IS NULL ORDER BY followed_at ASC")
    suspend fun listSelfFollowedNotYetUnfollowed(): List<SelfFollowed>

    @Query("UPDATE self_followed SET unfollowed_at = :ts WHERE username = :username AND unfollowed_at IS NULL")
    suspend fun markUnfollowed(username: String, ts: Long = System.currentTimeMillis())

    @Query("DELETE FROM pending_username WHERE status = 'PENDING'")
    suspend fun clearQueue()

    @Insert
    suspend fun log(action: ActionLog)

    @Query("SELECT * FROM action_log ORDER BY ts DESC, id DESC LIMIT :limit")
    fun observeRecentLogs(limit: Int = 20): Flow<List<ActionLog>>

    @Query("SELECT * FROM action_log ORDER BY ts DESC, id DESC")
    fun observeAllLogs(): Flow<List<ActionLog>>

    @Query("SELECT COUNT(*) FROM pending_username WHERE status = 'PENDING'")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM self_followed")
    fun observeFollowedTotalCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM self_followed WHERE unfollowed_at IS NOT NULL")
    fun observeUnfollowedTotalCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM pending_username WHERE status = 'FAILED'")
    fun observeFailedCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM action_log WHERE type = 'FOLLOW' AND result = 'SUCCESS' AND ts >= :sinceTs")
    suspend fun countSuccessfulFollowsSince(sinceTs: Long): Int

    @Query("SELECT COUNT(*) FROM action_log WHERE type = 'API_SCHEMA'")
    suspend fun countApiSchemaLogs(): Int
}
