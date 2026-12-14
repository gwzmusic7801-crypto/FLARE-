package com.example.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

object QueueStatus {
    const val PENDING = "PENDING"
    const val FOLLOWED = "FOLLOWED"
    const val FAILED = "FAILED"
}

object ActionType {
    const val FOLLOW = "FOLLOW"
    const val UNFOLLOW = "UNFOLLOW"
    const val FETCH_SERVICES = "FETCH_SERVICES"
    const val API_SCHEMA = "API_SCHEMA"
    const val SESSION = "SESSION"
    const val ENGINE = "ENGINE"
}

@Entity(
    tableName = "pending_username",
    indices = [Index(value = ["username"], unique = true)],
)
data class PendingUsername(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val username: String,
    @ColumnInfo(name = "added_at") val addedAt: Long = System.currentTimeMillis(),
    val status: String = QueueStatus.PENDING,
    val attempts: Int = 0,
    @ColumnInfo(name = "last_error") val lastError: String? = null,
)

@Entity(
    tableName = "self_followed",
    indices = [Index(value = ["username"], unique = true)],
)
data class SelfFollowed(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val username: String,
    val uid: String,
    @ColumnInfo(name = "followed_at") val followedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "unfollowed_at") val unfollowedAt: Long? = null,
)

@Entity(tableName = "action_log")
data class ActionLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ts: Long = System.currentTimeMillis(),
    val type: String,
    val username: String,
    val result: String,
    val error: String? = null,
)
