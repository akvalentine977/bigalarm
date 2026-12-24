package com.akvalentine.bigalarm.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A deleted alarm definition (schema version 3): its [uuid], when it was deleted ([deletedAt],
 * epoch millis), the [revision] the deletion is (one past the alarm's last) and the [origin] that
 * deleted it. Written in the same transaction as the delete ([AlarmDao.deleteWithTombstone]), so a
 * later sync can tell an alarm deleted here from one never seen here. Nothing reads it yet but tests.
 */
@Entity(tableName = "deleted_alarms")
data class DeletedAlarmEntity(
    @PrimaryKey val uuid: String,
    val deletedAt: Long,
    val revision: Long,
    val origin: String,
)
