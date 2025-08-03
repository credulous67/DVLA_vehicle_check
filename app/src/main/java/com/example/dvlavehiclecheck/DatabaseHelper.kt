package com.example.dvlavehiclecheck

import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.provider.BaseColumns

object DbContract {
    object VehicleEntry : BaseColumns {
        const val TABLE_NAME = "vehicle_checks"
        const val COLUMN_NAME_TIMESTAMP = "timestamp"
        const val COLUMN_NAME_LATITUDE = "latitude"
        const val COLUMN_NAME_LONGITUDE = "longitude"
        const val COLUMN_NAME_API_RESPONSE = "api_response"
    }
}

class DatabaseHelper(context: Context) : SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(SQL_CREATE_ENTRIES)
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL(SQL_DELETE_ENTRIES)
        onCreate(db)
    }

    fun getRecordCount(): Long {
        val db = readableDatabase
        return DatabaseUtils.queryNumEntries(db, DbContract.VehicleEntry.TABLE_NAME)
    }

    companion object {
        const val DATABASE_VERSION = 1
        const val DATABASE_NAME = "VehicleCheck.db"

        private const val SQL_CREATE_ENTRIES =
            "CREATE TABLE ${DbContract.VehicleEntry.TABLE_NAME} (" +
                    "${BaseColumns._ID} INTEGER PRIMARY KEY," +
                    "${DbContract.VehicleEntry.COLUMN_NAME_TIMESTAMP} TEXT," +
                    "${DbContract.VehicleEntry.COLUMN_NAME_LATITUDE} REAL," +
                    "${DbContract.VehicleEntry.COLUMN_NAME_LONGITUDE} REAL," +
                    "${DbContract.VehicleEntry.COLUMN_NAME_API_RESPONSE} TEXT)"

        private const val SQL_DELETE_ENTRIES = "DROP TABLE IF EXISTS ${DbContract.VehicleEntry.TABLE_NAME}"
    }
}