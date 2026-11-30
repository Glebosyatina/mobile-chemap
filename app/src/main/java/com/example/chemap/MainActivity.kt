package com.example.chemap

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import com.yandex.mapkit.Animation
import com.yandex.mapkit.GeoObject
import com.yandex.mapkit.MapKitFactory
import com.yandex.mapkit.ScreenPoint
import com.yandex.mapkit.ScreenRect
import com.yandex.mapkit.geometry.Geometry
import com.yandex.mapkit.geometry.Point
import com.yandex.mapkit.location.Location
import com.yandex.mapkit.location.LocationListener
import com.yandex.mapkit.location.LocationManager
import com.yandex.mapkit.location.LocationStatus
import com.yandex.mapkit.location.Purpose
import com.yandex.mapkit.location.SubscriptionSettings
import com.yandex.mapkit.location.UseInBackground
import com.yandex.mapkit.map.CameraListener
import com.yandex.mapkit.map.CameraPosition
import com.yandex.mapkit.map.CameraUpdateReason
import com.yandex.mapkit.map.Map
import com.yandex.mapkit.map.MapObjectTapListener
import com.yandex.mapkit.map.VisibleRegionUtils
import com.yandex.mapkit.mapview.MapView
import com.yandex.mapkit.search.Response
import com.yandex.mapkit.search.SearchFactory
import com.yandex.mapkit.search.SearchManager
import com.yandex.mapkit.search.SearchManagerType
import com.yandex.mapkit.search.SearchOptions
import com.yandex.mapkit.search.Session
import com.yandex.mapkit.user_location.UserLocationLayer
import com.yandex.runtime.Error
import java.lang.ref.WeakReference

class MainActivity : ComponentActivity() {

    private lateinit var userLocationLayer: UserLocationLayer
    private val CHEREPOVETS_POINT = Point(59.1269, 37.9099)

    private lateinit var mapView: MapView

    private lateinit var locationManager: LocationManager
    private lateinit var singleLocationListener: LocationListener

    // 1. Храним сильную ссылку на слушатель камеры, чтобы GC его не удалил
    private lateinit var cameraListener: CameraListener
    // 2. Храним WeakReference для передачи в MapKit
    private lateinit var cameraListenerRef: WeakReference<CameraListener>

    // Поиск мест (доступен только в full-версии MapKit)
    private lateinit var searchInput: EditText
    private lateinit var searchManager: SearchManager
    // Сессию держим сильной ссылкой, иначе незавершённый запрос может быть отменён
    private var searchSession: Session? = null

    // Слушатели поиска: сильная ссылка в поле, в MapKit передаём WeakReference
    private val resultTapListener = MapObjectTapListener { mapObject, _ ->
        val name = (mapObject.userData as? GeoObject)?.name
        if (!name.isNullOrEmpty()) {
            Toast.makeText(this, name, Toast.LENGTH_SHORT).show()
        }
        true
    }
    private val resultTapListenerRef = WeakReference(resultTapListener)

    private val searchListener = object : Session.SearchListener {
        override fun onSearchResponse(response: Response) {
            showSearchResults(response)
        }

        override fun onSearchError(error: Error) {
            Log.e("MapKitDebug", "❌ Ошибка поиска: ${error.description}")
            isSearchActive = false
            Toast.makeText(
                this@MainActivity,
                getString(R.string.search_error, error.description),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    // Переменные для логики возврата камеры
    private var latestLocation: Location? = null
    private var isUserInteracting = false
    private var isSearchActive = false
    private val idleHandler = Handler(Looper.getMainLooper())

    private val returnToUserRunnable = Runnable {
        Log.d("MapKitDebug", "⏱️ Прошло 10 секунд бездействия. Снимаем блокировку и возвращаем камеру.")
        isUserInteracting = false

        // Пока активен поиск, камеру на пользователя не возвращаем
        if (isSearchActive) return@Runnable

        latestLocation?.let { location ->
            moveCameraToPoint(location.position)
        }
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val fineLocationGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarseLocationGranted = permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true

        if (fineLocationGranted || coarseLocationGranted) {
            enableUserLocationLayer()
        } else {
            Log.w("MapKitDebug", "❌ Разрешения на геолокацию не предоставлены")
            Toast.makeText(this, "Нет доступа к геолокации", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            MapKitFactory.setApiKey(BuildConfig.MAPKIT_API_KEY)
            MapKitFactory.initialize(this)

            setContentView(R.layout.main_activity)
            mapView = findViewById(R.id.mapview)

            // 3. Инициализируем слушатель и создаем для него WeakReference
            cameraListener = object : CameraListener {
                override fun onCameraPositionChanged(
                    map: Map,
                    cameraPosition: CameraPosition,
                    cameraUpdateReason: CameraUpdateReason,
                    finished: Boolean
                ) {
                    if (cameraUpdateReason == CameraUpdateReason.GESTURES) {
                        Log.d("MapKitDebug", "👆 Жест пользователя. Блокируем авто-возврат на 10 сек.")
                        isUserInteracting = true
                        resetIdleTimer()
                    }
                }
            }
            cameraListenerRef = WeakReference(cameraListener)

            // 4. Передаем именно WeakReference в метод addCameraListener
            mapView.mapWindow.map.addCameraListener(cameraListenerRef)

            // Инициализация поиска мест (SearchManager доступен во full-версии MapKit)
            searchManager = SearchFactory.getInstance()
                .createSearchManager(SearchManagerType.COMBINED)
            setupSearch()

            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
                requestPermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            } else {
                enableUserLocationLayer()
            }
        } catch (e: Exception) {
            Log.e("MapKitDebug", "КРИТИЧЕСКАЯ ОШИБКА при инициализации: ${e.message}", e)
            Toast.makeText(this, "Ошибка инициализации карты: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onStart() {
        super.onStart()
        MapKitFactory.getInstance().onStart()
        mapView.onStart()
    }

    override fun onStop() {
        // 5. Обязательно удаляем слушатель при остановке, передавая тот же WeakReference
        mapView.mapWindow.map.removeCameraListener(cameraListenerRef)
        mapView.onStop()
        MapKitFactory.getInstance().onStop()
        idleHandler.removeCallbacks(returnToUserRunnable)
        super.onStop()
    }

    private fun enableUserLocationLayer() {
        userLocationLayer = MapKitFactory.getInstance()
            .createUserLocationLayer(mapView.mapWindow)

        userLocationLayer.setVisible(true)
        userLocationLayer.isHeadingModeActive = false
        userLocationLayer.isAutoZoomEnabled = false

        locationManager = MapKitFactory.getInstance().createLocationManager()
        moveCameraToCurrentLocation()
    }

    private fun moveCameraToCurrentLocation() {
        val listener = object : LocationListener {
            override fun onLocationUpdated(location: Location) {
                val userPoint = location.position

                if (userPoint.latitude == 0.0 && userPoint.longitude == 0.0) {
                    return
                }

                latestLocation = location
                Log.d("MapKitDebug", "✅ Обновлены координаты: ${userPoint.latitude}, ${userPoint.longitude}")

                if (!isUserInteracting && !isSearchActive) {
                    Log.d("MapKitDebug", "🚀 Перемещаем камеру на пользователя.")
                    moveCameraToPoint(userPoint)
                }
            }

            override fun onLocationStatusUpdated(status: LocationStatus) {
                Log.d("MapKitDebug", "📡 Статус локации: $status")
            }
        }

        singleLocationListener = listener

        val settings = SubscriptionSettings(
            UseInBackground.DISALLOW,
            Purpose.STATIC_DISPLAY_LOCATION
        )

        locationManager.subscribeForLocationUpdates(
            settings,
            WeakReference(listener)
        )
    }

    private fun moveCameraToPoint(point: Point) {
        mapView.map.move(
            CameraPosition(point, 16.0f, 0.0f, 0.0f),
            Animation(Animation.Type.SMOOTH, 1.0f),
            null
        )
    }

    private fun resetIdleTimer() {
        idleHandler.removeCallbacks(returnToUserRunnable)
        idleHandler.postDelayed(returnToUserRunnable, 10_000) // 10 секунд
    }

    // ─── Поиск мест ─────────────────────────────────────────────────────

    private fun setupSearch() {
        searchInput = findViewById(R.id.search_query)
        val searchButton = findViewById<ImageButton>(R.id.search_button)

        // Кнопка поиска
        searchButton.setOnClickListener { startSearch() }

        // Нажатие клавиши «Поиск» на клавиатуре
        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                startSearch()
                true
            } else {
                false
            }
        }

        // Очистка результатов при удалении текста
        searchInput.doAfterTextChanged { text ->
            if (text.isNullOrBlank()) {
                resetSearchState()
            }
        }

        // Область фокусировки камеры — учитываем строку поиска
        mapView.mapWindow.focusRect = ScreenRect(
            ScreenPoint(0f, 72f * resources.displayMetrics.density),
            ScreenPoint(mapView.mapWindow.width(), mapView.mapWindow.height())
        )
    }

    private fun startSearch() {
        val query = searchInput.text.toString().trim()
        if (query.isEmpty()) {
            resetSearchState()
            return
        }

        hideKeyboard()
        idleHandler.removeCallbacks(returnToUserRunnable)

        // Ограничиваем поиск видимой областью карты
        val searchGeometry = VisibleRegionUtils.toPolygon(mapView.map.visibleRegion)
        searchSession?.cancel()
        searchSession = searchManager.submit(
            query,
            searchGeometry,
            SearchOptions().apply { resultPageSize = 12 },
            searchListener
        )
    }

    private fun resetSearchState() {
        searchSession?.cancel()
        searchSession = null
        isSearchActive = false
        mapView.map.mapObjects.clear()
    }

    private fun showSearchResults(response: Response) {
        val mapObjects = mapView.map.mapObjects
        mapObjects.clear()

        val points = mutableListOf<Point>()
        response.collection.children.forEach { child ->
            val geoObject = child.obj ?: return@forEach
            // geometry.firstOrNull()?.point — геометрия гео-объекта
            val point = geoObject.geometry.firstOrNull()?.point ?: return@forEach
            points.add(point)

            mapObjects.addPlacemark().apply {
                geometry = point
                userData = geoObject
                addTapListener(resultTapListenerRef)
            }
        }

        if (points.isEmpty()) {
            isSearchActive = false
            Toast.makeText(this, R.string.search_no_results, Toast.LENGTH_SHORT).show()
            return
        }

        // Показываем результаты: блокируем авто-возврат на пользователя
        isSearchActive = true
        idleHandler.removeCallbacks(returnToUserRunnable)

        val camera = mapView.map.cameraPosition
        val targetPosition = if (points.size == 1) {
            CameraPosition(points.first(), camera.zoom, camera.azimuth, camera.tilt)
        } else {
            response.metadata.boundingBox?.let { bbox ->
                mapView.map.cameraPosition(Geometry.fromBoundingBox(bbox))
            } ?: camera
        }

        mapView.map.move(targetPosition, Animation(Animation.Type.SMOOTH, 0.5f), null)
    }

    private fun hideKeyboard() {
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(searchInput.windowToken, 0)
    }
}