package com.example.chemap.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "profile")
data class UserProfile(
    @PrimaryKey
    val id: Int = 1,
    val fullName: String = "",
    val university: String = "",
    val homeAddress: String = "",
    val homeLatitude: Double? = null,
    val homeLongitude: Double? = null
)

@Entity(tableName = "university_buildings")
data class UniversityBuilding(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val address: String,
    val latitude: Double,
    val longitude: Double
)

@Entity(tableName = "rest_places")
data class RestPlace(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val address: String,
    val latitude: Double,
    val longitude: Double
)