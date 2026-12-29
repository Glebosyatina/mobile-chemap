package com.example.chemap.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

@Dao
interface UserProfileDao {
    @Query("SELECT * FROM profile WHERE id = 1 LIMIT 1")
    suspend fun getProfile(): UserProfile?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateProfile(profile: UserProfile)

    @Query("DELETE FROM profile")
    suspend fun clearProfile()
}

@Dao
interface UniversityBuildingDao {
    @Query("SELECT * FROM university_buildings")
    suspend fun getAll(): List<UniversityBuilding>

    @Insert
    suspend fun insert(building: UniversityBuilding)

    @Query("DELETE FROM university_buildings WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM university_buildings")
    suspend fun clearAll()
}

@Dao
interface RestPlaceDao {
    @Query("SELECT * FROM rest_places")
    suspend fun getAll(): List<RestPlace>

    @Insert
    suspend fun insert(place: RestPlace)

    @Query("DELETE FROM rest_places WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM rest_places")
    suspend fun clearAll()
}