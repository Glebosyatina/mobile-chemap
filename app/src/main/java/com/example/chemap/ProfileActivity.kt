package com.example.chemap

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.example.chemap.data.*
import com.yandex.mapkit.geometry.BoundingBox
import com.yandex.mapkit.geometry.Geometry
import com.yandex.mapkit.geometry.Point
import com.yandex.mapkit.search.Response
import com.yandex.mapkit.search.SearchFactory
import com.yandex.mapkit.search.SearchManager
import com.yandex.mapkit.search.SearchManagerType
import com.yandex.mapkit.search.SearchOptions
import com.yandex.mapkit.search.Session
import com.yandex.runtime.Error
import kotlinx.coroutines.launch

class ProfileActivity : ComponentActivity() {

    private lateinit var database: AppDatabase
    private lateinit var fullNameInput: EditText
    private lateinit var universityInput: EditText
    private lateinit var homeAddressInput: EditText
    private lateinit var buildingsContainer: LinearLayout

    private lateinit var buildingNameInput: EditText
    private lateinit var buildingAddressInput: EditText

    private val searchManager: SearchManager by lazy {
        SearchFactory.getInstance().createSearchManager(SearchManagerType.COMBINED)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_profile)

        database = AppDatabase.getInstance(this)

        fullNameInput = findViewById(R.id.profile_full_name)
        universityInput = findViewById(R.id.profile_university)
        homeAddressInput = findViewById(R.id.profile_home_address)
        buildingsContainer = findViewById(R.id.profile_buildings_list)
        buildingNameInput = findViewById(R.id.building_name)
        buildingAddressInput = findViewById(R.id.building_address)

        findViewById<Button>(R.id.profile_save).setOnClickListener { saveProfile() }
        findViewById<Button>(R.id.building_add).setOnClickListener { addBuilding() }

        loadProfile()
        loadBuildings()
    }

    private fun loadProfile() {
        lifecycleScope.launch {
            val profile = database.userProfileDao().getProfile()
            profile?.let {
                fullNameInput.setText(it.fullName)
                universityInput.setText(it.university)
                homeAddressInput.setText(it.homeAddress)
            }
        }
    }

    private fun saveProfile() {
        val fullName = fullNameInput.text.toString().trim()
        val university = universityInput.text.toString().trim()
        val homeAddress = homeAddressInput.text.toString().trim()

        if (fullName.isEmpty() || university.isEmpty()) {
            Toast.makeText(this, R.string.profile_required_fields, Toast.LENGTH_SHORT).show()
            return
        }

        lifecycleScope.launch {
            val existing = database.userProfileDao().getProfile()
            // Сохраняем уже геокодированные координаты дома, если они есть
            val profile = UserProfile(
                id = 1,
                fullName = fullName,
                university = university,
                homeAddress = homeAddress,
                homeLatitude = if (existing?.homeAddress == homeAddress) existing.homeLatitude else null,
                homeLongitude = if (existing?.homeAddress == homeAddress) existing.homeLongitude else null
            )
            database.userProfileDao().insertOrUpdateProfile(profile)
            Toast.makeText(this@ProfileActivity, R.string.profile_saved, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    // ─── Корпуса вуза ────────────────────────────────────────────────────

    private fun loadBuildings() {
        lifecycleScope.launch {
            val buildings = database.universityBuildingDao().getAll()
            buildingsContainer.removeAllViews()
            buildings.forEach { building ->
                val row = LinearLayout(this@ProfileActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    orientation = LinearLayout.HORIZONTAL
                }
                row.addView(
                    TextView(this@ProfileActivity).apply {
                        text = "🤓 ${building.name} — ${building.address}"
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    }
                )
                val removeButton = Button(this@ProfileActivity).apply {
                    text = "✕"
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    setOnClickListener {
                        lifecycleScope.launch {
                            database.universityBuildingDao().deleteById(building.id)
                            loadBuildings()
                        }
                    }
                }
                row.addView(removeButton)
                buildingsContainer.addView(row)
            }
        }
    }

    private fun addBuilding() {
        val name = buildingNameInput.text.toString().trim()
        val address = buildingAddressInput.text.toString().trim()

        if (name.isEmpty() || address.isEmpty()) {
            Toast.makeText(this, R.string.profile_required_fields, Toast.LENGTH_SHORT).show()
            return
        }

        // Геокодируем адрес корпуса через MapKit Search (bbox района Череповца)
        val searchGeometry = Geometry.fromBoundingBox(
            BoundingBox(Point(58.9, 37.5), Point(59.4, 38.3))
        )
        searchManager.submit(
            address,
            searchGeometry,
            SearchOptions().apply { resultPageSize = 1 },
            object : Session.SearchListener {
                override fun onSearchResponse(response: Response) {
                    val point: Point? = response.collection.children.firstOrNull()
                        ?.obj?.geometry?.firstOrNull()?.point
                    if (point == null) {
                        Toast.makeText(
                            this@ProfileActivity,
                            getString(R.string.route_not_found, address),
                            Toast.LENGTH_SHORT
                        ).show()
                        return
                    }
                    lifecycleScope.launch {
                        database.universityBuildingDao().insert(
                            UniversityBuilding(
                                name = name,
                                address = address,
                                latitude = point.latitude,
                                longitude = point.longitude
                            )
                        )
                        buildingNameInput.setText("")
                        buildingAddressInput.setText("")
                        Toast.makeText(this@ProfileActivity, R.string.profile_building_added, Toast.LENGTH_SHORT).show()
                        loadBuildings()
                    }
                }

                override fun onSearchError(error: Error) {
                    Toast.makeText(
                        this@ProfileActivity,
                        getString(R.string.route_error, error.toString()),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }
}