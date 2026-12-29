package com.example.rushrunner.storage

import android.content.Context
import com.example.rushrunner.gameplay.DistanceRecordStore

internal class SharedPreferencesDistanceRecordStore(context: Context) : DistanceRecordStore {
    private val preferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun readBestDistanceMeters(): Long =
        preferences.getLong(KEY_BEST_DISTANCE_METERS, 0L).coerceAtLeast(0L)

    override fun writeBestDistanceMeters(bestDistanceMeters: Long) {
        preferences.edit()
            .putLong(KEY_BEST_DISTANCE_METERS, bestDistanceMeters.coerceAtLeast(0L))
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "rush_runner_records"
        const val KEY_BEST_DISTANCE_METERS = "best_distance_meters"
    }
}
