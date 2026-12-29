package com.example.chemap

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TabHost
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import com.yandex.mapkit.Animation
import com.yandex.mapkit.GeoObject
import com.yandex.mapkit.MapKitFactory
import com.yandex.mapkit.RequestPoint
import com.yandex.mapkit.RequestPointType
import com.yandex.mapkit.ScreenPoint
import com.yandex.mapkit.ScreenRect
import com.yandex.mapkit.directions.DirectionsFactory
import com.yandex.mapkit.directions.driving.DrivingOptions
import com.yandex.mapkit.directions.driving.DrivingRoute
import com.yandex.mapkit.directions.driving.DrivingRouter
import com.yandex.mapkit.directions.driving.DrivingRouterType
import com.yandex.mapkit.directions.driving.DrivingSession
import com.yandex.mapkit.directions.driving.VehicleOptions
import com.yandex.mapkit.geometry.BoundingBox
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
import com.yandex.mapkit.map.IconStyle
import com.yandex.mapkit.map.InputListener
import com.yandex.mapkit.map.Map
import com.yandex.mapkit.map.MapObjectCollection
import com.yandex.mapkit.map.MapObjectTapListener
import com.yandex.mapkit.map.VisibleRegionUtils
import com.yandex.mapkit.mapview.MapView
import com.yandex.mapkit.search.Response
import com.yandex.mapkit.search.SearchFactory
import com.yandex.mapkit.search.SearchManager
import com.yandex.mapkit.search.SearchManagerType
import com.yandex.mapkit.search.SearchOptions
import com.yandex.mapkit.search.SearchType
import com.yandex.mapkit.search.Session
import com.yandex.mapkit.user_location.UserLocationLayer
import com.yandex.runtime.Error
import com.yandex.runtime.image.ImageProvider
import com.example.chemap.data.*
import kotlinx.coroutines.*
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
            Log.e("MapKitDebug", "❌ Ошибка поиска: ${error}")
            isSearchActive = false
            Toast.makeText(
                this@MainActivity,
                getString(R.string.search_error, error.toString()),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    // ─── Маршрут (вкладка «Маршрут») ───────────────────────────────────────
    private lateinit var tabHost: TabHost
    private lateinit var routeFromInput: EditText
    private lateinit var routeToInput: EditText
    private lateinit var drivingRouter: DrivingRouter

    // ─── Места отдыха (вкладка «Места отдыха») ─────────────────────────────
    private lateinit var restNameInput: EditText
    private lateinit var restAddressInput: EditText
    private lateinit var database: AppDatabase
    private lateinit var restCollection: MapObjectCollection
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    // ─── Профиль (вкладка «Профиль») ────────────────────────────────────────
    private lateinit var profileFullNameInput: EditText
    private lateinit var profileUniversityInput: EditText
    private lateinit var profileHomeAddressInput: EditText
    private lateinit var buildingsContainer: LinearLayout
    private lateinit var buildingNameInput: EditText
    private lateinit var buildingAddressInput: EditText

    // Сессии держим сильными ссылками до получения результата
    private var drivingSession: DrivingSession? = null
    private val geocodeSessions = mutableListOf<Session>()

    // Выбранные точки: null — ещё не выбраны/не геокодированы
    private var routeFromPoint: Point? = null
    private var routeToPoint: Point? = null

    // Точка, выбранная долгим нажатием на карте. Используется при добавлении
    // места/корпуса/дома, чтобы метка ставилась точно в точку касания,
    // а не в центр района, который вернёт геокодинг текстового адреса
    private var longTapPoint: Point? = null

    // Отдельная коллекция для маршрута, чтобы не смешивать с результатами поиска
    private lateinit var routeCollection: MapObjectCollection
    // Отдельная коллекция для результатов поиска: очистка корневой mapObjects
    // снесла бы вложенные коллекции с маркерами и маршрутом
    private lateinit var searchCollection: MapObjectCollection

    private val drivingRouteListener = object : DrivingSession.DrivingRouteListener {
        override fun onDrivingRoutes(routes: MutableList<DrivingRoute>) {
            showRoute(routes.firstOrNull())
        }

        override fun onDrivingRoutesError(error: Error) {
            Log.e("MapKitDebug", "❌ Ошибка маршрута: $error")
            isRouteActive = false
            Toast.makeText(
                this@MainActivity,
                getString(R.string.route_error, error.toString()),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // Долгий тап по карте выбирает адрес для любого поля адреса
    private val routeInputListener = object : InputListener {
        override fun onMapTap(map: Map, point: Point) = Unit

        override fun onMapLongTap(map: Map, point: Point) {
            // Сохраняем точную точку касания: при добавлении места/корпуса/дома
            // она будет использована вместо геокодинга текстового адреса,
            // чтобы метка ставилась ровно в точку нажатия, а не в район
            longTapPoint = point

            // Цель — поле адреса, которое сейчас в фокусе; если фокуса нет,
            // заполняем первое пустое поле маршрута
            val applyAddress: (String) -> Unit = when {
                routeFromInput.hasFocus() -> { addr ->
                    routeFromInput.setText(addr)
                    routeFromPoint = point
                }
                routeToInput.hasFocus() -> { addr ->
                    routeToInput.setText(addr)
                    routeToPoint = point
                }
                profileHomeAddressInput.hasFocus() -> { addr ->
                    profileHomeAddressInput.setText(addr)
                }
                buildingAddressInput.hasFocus() -> { addr ->
                    buildingAddressInput.setText(addr)
                }
                restAddressInput.hasFocus() -> { addr ->
                    restAddressInput.setText(addr)
                }
                routeFromInput.text.isNullOrBlank() -> { addr ->
                    routeFromInput.setText(addr)
                    routeFromPoint = point
                }
                else -> { addr ->
                    routeToInput.setText(addr)
                    routeToPoint = point
                }
            }

            // Обратный геокодинг: получаем адрес по координатам и подставляем в поле
            reverseGeocode(point, applyAddress)
        }
    }
    private val routeInputListenerRef = WeakReference(routeInputListener)

    // Переменные для логики возврата камеры
    private var latestLocation: Location? = null
    private var isUserInteracting = false
    private var isSearchActive = false
    private var isRouteActive = false
    private val idleHandler = Handler(Looper.getMainLooper())

    private val returnToUserRunnable = Runnable {
        Log.d("MapKitDebug", "⏱️ Прошло 10 секунд бездействия. Снимаем блокировку и возвращаем камеру.")
        isUserInteracting = false

        // Пока активен поиск или построен маршрут, камеру на пользователя не возвращаем
        if (isSearchActive || isRouteActive) return@Runnable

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

            // Инициализация вкладок и автомобильной маршрутизации (full-версия MapKit)
            drivingRouter = DirectionsFactory.getInstance()
                .createDrivingRouter(DrivingRouterType.COMBINED)
            // Отдельная вложенная коллекция для маршрута. Вложенная коллекция — это
            // тоже MapObject, поэтому её нельзя чистить через mapObjects.clear()
            routeCollection = mapView.map.mapObjects.addCollection()
            searchCollection = mapView.map.mapObjects.addCollection()
            mapView.map.addInputListener(routeInputListenerRef)
            setupTabs()

            // Инициализация базы данных и маркеров. Маркеры живут в отдельной
            // коллекции, чтобы поиск и маршруты не стирали их вместе с корневой
            database = AppDatabase.getInstance(this)
            restCollection = mapView.map.mapObjects.addCollection()
            loadMapMarkers()
            setupProfileTab()
            setupRestPlaceInput()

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
        mapView.mapWindow.map.removeInputListener(routeInputListenerRef)
        drivingSession?.cancel()
        mapView.onStop()
        MapKitFactory.getInstance().onStop()
        idleHandler.removeCallbacks(returnToUserRunnable)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // После возвращения из профиля обновляем маркеры (мог измениться адрес дома).
        // Коллекция должна быть уже создана в onCreate
        if (::database.isInitialized && ::restCollection.isInitialized) {
            loadMapMarkers()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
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

                if (!isUserInteracting && !isSearchActive && !isRouteActive) {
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
            ScreenPoint(mapView.mapWindow.width().toFloat(), mapView.mapWindow.height().toFloat())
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
        searchCollection.clear()
    }

    private fun showSearchResults(response: Response) {
        val mapObjects = searchCollection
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
        imm?.hideSoftInputFromWindow(currentFocus?.windowToken ?: window.decorView.windowToken, 0)
    }

    // ─── Вкладки ─────────────────────────────────────────────────────────

    private fun setupTabs() {
        tabHost = findViewById(R.id.tab_host)
        routeFromInput = findViewById(R.id.route_from)
        routeToInput = findViewById(R.id.route_to)

        tabHost.setup()

        // Кастомные индикаторы вкладок: одна строка, уменьшенный шрифт,
        // равное распределение по ширине — иначе системный стиль переносит
        // длинные надписи («Маршрут», «Места отдыха», «Профиль») на две строки
        fun tabIndicator(label: String): View {
            val textView = TextView(this).apply {
                text = label
                textSize = 11f
                setSingleLine(true)
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setPadding(4, 16, 4, 16)
            }
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(
                    textView,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                )
            }
            return container
        }

        tabHost.addTab(tabHost.newTabSpec("search").apply {
            setIndicator(tabIndicator(getString(R.string.tab_search)))
            setContent(R.id.tab_search)
        })
        tabHost.addTab(tabHost.newTabSpec("route").apply {
            setIndicator(tabIndicator(getString(R.string.tab_route)))
            setContent(R.id.tab_route)
        })
        tabHost.addTab(tabHost.newTabSpec("rest").apply {
            setIndicator(tabIndicator(getString(R.string.tab_rest)))
            setContent(R.id.tab_rest)
        })
        tabHost.addTab(tabHost.newTabSpec("profile").apply {
            setIndicator(tabIndicator(getString(R.string.tab_profile)))
            setContent(R.id.tab_profile)
        })

        tabHost.setOnTabChangedListener {
            hideKeyboard()
        }

        findViewById<Button>(R.id.route_build).setOnClickListener { buildRoute() }
        findViewById<Button>(R.id.route_clear).setOnClickListener { clearRoute() }

        // При ручном редактировании текста сбрасываем привязанную координату
        routeFromInput.doAfterTextChanged {
            if (routeFromInput.hasFocus()) {
                routeFromPoint = null
                isRouteActive = false
            }
        }
        routeToInput.doAfterTextChanged {
            if (routeToInput.hasFocus()) {
                routeToPoint = null
                isRouteActive = false
            }
        }

        // Enter на поле «Куда» — построить маршрут
        routeToInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                buildRoute()
                true
            } else {
                false
            }
        }
    }

    // ─── Маршрут ─────────────────────────────────────────────────────────

    private fun buildRoute() {
        val fromText = routeFromInput.text.toString().trim()
        val toText = routeToInput.text.toString().trim()

        // «Куда» обязательно должно быть задано (точкой на карте или текстом)
        if (routeToPoint == null && toText.isEmpty()) {
            Toast.makeText(this, R.string.route_no_destination, Toast.LENGTH_SHORT).show()
            return
        }

        // «Откуда»: выбранная точка → текст → текущая позиция пользователя
        if (routeFromPoint == null && fromText.isEmpty()) {
            val current = latestLocation?.position
            if (current == null) {
                Toast.makeText(this, R.string.route_no_location, Toast.LENGTH_SHORT).show()
                return
            }
            routeFromPoint = current
        }

        hideKeyboard()
        idleHandler.removeCallbacks(returnToUserRunnable)
        routeCollection.clear()
        geocodeSessions.forEach { it.cancel() }
        geocodeSessions.clear()

        // Собираем задачи на геокодинг: текстовые поля без выбранной координаты
        val tasks = buildList {
            if (routeFromPoint == null && fromText.isNotEmpty()) {
                add(GeocodeTask(fromText) { routeFromPoint = it })
            }
            if (routeToPoint == null) {
                add(GeocodeTask(toText) { routeToPoint = it })
            }
        }

        resolvePointsAndBuildRoute(tasks)
    }

    private fun resolvePointsAndBuildRoute(tasks: List<GeocodeTask>) {
        if (tasks.isEmpty()) {
            requestRoutes()
            return
        }

        val pending = tasks.toMutableList()
        val task = pending.removeAt(0)

        // Точный геокодинг адреса (по всему миру, выбор самого точного объекта)
        geocodeAddressPrecise(task.query) { point ->
            if (point == null) {
                Toast.makeText(
                    this,
                    getString(R.string.route_not_found, task.query),
                    Toast.LENGTH_SHORT
                ).show()
                isRouteActive = false
                return@geocodeAddressPrecise
            }
            task.onResolved(point)
            resolvePointsAndBuildRoute(pending)
        }
    }

    private fun requestRoutes() {
        val from = routeFromPoint ?: return
        val to = routeToPoint ?: return

        val requestPoints = listOf(
            RequestPoint(from, RequestPointType.WAYPOINT, null, null, null),
            RequestPoint(to, RequestPointType.WAYPOINT, null, null, null)
        )

        isRouteActive = true
        drivingSession?.cancel()
        drivingSession = drivingRouter.requestRoutes(
            requestPoints,
            DrivingOptions(),
            VehicleOptions(),
            drivingRouteListener
        )
    }

    private fun showRoute(route: DrivingRoute?) {
        routeCollection.clear()
        if (route == null) {
            isRouteActive = false
            return
        }

        routeFromPoint?.let { point ->
            routeCollection.addPlacemark().apply {
                geometry = point
                setIcon(
                    markerIcon(R.drawable.ic_route_start),
                    IconStyle().apply { scale = 0.8f }
                )
            }
        }
        routeToPoint?.let { point ->
            routeCollection.addPlacemark().apply {
                geometry = point
                setIcon(
                    markerIcon(R.drawable.ic_route_end),
                    IconStyle().apply { scale = 0.8f }
                )
            }
        }

        // Рисуем маршрут
        routeCollection.addPolyline(route.geometry).apply {
            zIndex = 10f
            setStrokeColor(ContextCompat.getColor(this@MainActivity, R.color.purple_500))
            style = style.apply {
                strokeWidth = 5f
                outlineColor = ContextCompat.getColor(this@MainActivity, R.color.black)
                outlineWidth = 3f
            }
        }

        // Вписываем камеру в рамку из точек отправления и назначения
        val points = listOfNotNull(routeFromPoint, routeToPoint)
        if (points.isEmpty()) {
            isRouteActive = false
            return
        }

        val targetPosition = if (points.size == 1) {
            CameraPosition(points.first(), 14f, 0f, 0f)
        } else {
            val southWest = Point(
                points.minOf { it.latitude },
                points.minOf { it.longitude }
            )
            val northEast = Point(
                points.maxOf { it.latitude },
                points.maxOf { it.longitude }
            )
            mapView.map.cameraPosition(Geometry.fromBoundingBox(BoundingBox(southWest, northEast)))
        }

        mapView.map.move(targetPosition, Animation(Animation.Type.SMOOTH, 0.5f), null)
    }

    private fun clearRoute() {
        routeFromInput.setText("")
        routeToInput.setText("")
        routeFromPoint = null
        routeToPoint = null
        drivingSession?.cancel()
        drivingSession = null
        isRouteActive = false
        routeCollection.clear()
    }

    private fun formatPoint(point: Point): String =
        "%.6f, %.6f".format(point.latitude, point.longitude)

    // ─── Иконки маркеров ─────────────────────────────────────────────────

    // MapKit не рисует векторные drawable через ImageProvider.fromResource,
    // поэтому отрисовываем их в bitmap и кешируем провайдер по resource id
    private val markerIconCache = mutableMapOf<Int, ImageProvider>()

    private fun markerIcon(resId: Int): ImageProvider =
        markerIconCache.getOrPut(resId) {
            val drawable = ContextCompat.getDrawable(this, resId)
                ?: return@getOrPut ImageProvider.fromResource(this, resId)
            val sizePx = (24 * resources.displayMetrics.density).toInt().coerceAtLeast(24)
            val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(canvas)
            ImageProvider.fromBitmap(bitmap)
        }

    // ─── Обратный геокодинг ──────────────────────────────────────────────

    // Точный геокодинг адреса: ищет по всему миру (не по видимой области,
    // иначе адрес «притягивается» к центру экрана) и выбирает самый точный
    // объект — дом/здание, а не топоним уровня района или города
    private fun geocodeAddressPrecise(
        address: String,
        onResult: (Point?) -> Unit
    ) {
        // Пустая геометрия = поиск по всему миру, без ограничения областью экрана
        searchManager.submit(
            address,
            Geometry.fromBoundingBox(
                BoundingBox(Point(-90.0, -180.0), Point(90.0, 180.0))
            ),
            SearchOptions().apply {
                resultPageSize = 10
                searchTypes = SearchType.GEO.value
            },
            object : Session.SearchListener {
                override fun onSearchResponse(response: Response) {
                    val point = selectMostPrecisePoint(response)
                    if (point == null) {
                        onResult(null)
                    } else {
                        Log.d("MapKitDebug", "📍 Геокодинг «$address» → ${point.latitude}, ${point.longitude}")
                        onResult(point)
                    }
                }

                override fun onSearchError(error: Error) {
                    Log.e("MapKitDebug", "❌ Ошибка геокодинга «$address»: $error")
                    onResult(null)
                }
            }
        )
    }

    // Выбор наиболее точной точки из результатов: приоритет объектам с
    // конкретной геометрией (дом, здание), а не крупным топонимам (район, город)
    private fun selectMostPrecisePoint(response: Response): Point? {
        val objects = response.collection.children.mapNotNull { it.obj }
        if (objects.isEmpty()) return null

        // Считаем «точность» по размеру bounding box объекта: чем меньше,
        // тем конкретнее объект (дом точнее района)
        fun precisionScore(obj: GeoObject): Double {
            val bbox = obj.boundingBox ?: return Double.MAX_VALUE
            val latSpan = bbox.northEast.latitude - bbox.southWest.latitude
            val lonSpan = bbox.northEast.longitude - bbox.southWest.longitude
            return latSpan + lonSpan
        }

        return objects
            .filter { it.geometry.firstOrNull()?.point != null }
            .minByOrNull { precisionScore(it) }
            ?.geometry?.firstOrNull()?.point
    }

    // Получает адрес по координатам (обратный поиск MapKit) и отдаёт его в колбэк.
    // Выбирает самый конкретный объект (дом/здание), а не топоним уровня города,
    // и берёт его descriptionText (полный адрес). Если адрес не найден — координаты
    private fun reverseGeocode(point: Point, onResult: (String) -> Unit) {
        searchManager.submit(
            point,
            18,
            SearchOptions().apply {
                searchTypes = SearchType.GEO.value
                resultPageSize = 10
            },
            object : Session.SearchListener {
                override fun onSearchResponse(response: Response) {
                    // Сначала самый конкретный объект из списка (дом/здание,
                    // наименьший bbox) — metadata.toponym часто даёт город
                    val preciseObject = selectMostPreciseObject(response)

                    val address = preciseObject?.descriptionText
                        ?: preciseObject?.name
                        ?: response.metadata.toponym?.descriptionText
                    if (address.isNullOrBlank()) {
                        onResult(formatPoint(point))
                    } else {
                        Log.d("MapKitDebug", "📍 Обратный геокодинг → $address")
                        onResult(address)
                    }
                }

                override fun onSearchError(error: Error) {
                    Log.e("MapKitDebug", "❌ Ошибка обратного геокодинга: $error")
                    onResult(formatPoint(point))
                }
            }
        )
    }

    // Выбор самого конкретного объекта из результатов обратного поиска:
    // приоритет объектам с наименьшим bounding box (дом конкретнее города)
    private fun selectMostPreciseObject(response: Response): GeoObject? {
        val objects = response.collection.children.mapNotNull { it.obj }
        if (objects.isEmpty()) return null

        fun precisionScore(obj: GeoObject): Double {
            val bbox = obj.boundingBox ?: return Double.MAX_VALUE
            val latSpan = bbox.northEast.latitude - bbox.southWest.latitude
            val lonSpan = bbox.northEast.longitude - bbox.southWest.longitude
            return latSpan + lonSpan
        }

        return objects.minByOrNull { precisionScore(it) }
    }

    // ─── Профиль ─────────────────────────────────────────────────────────

    private fun setupProfileTab() {
        profileFullNameInput = findViewById(R.id.profile_full_name)
        profileUniversityInput = findViewById(R.id.profile_university)
        profileHomeAddressInput = findViewById(R.id.profile_home_address)
        buildingsContainer = findViewById(R.id.profile_buildings_list)
        buildingNameInput = findViewById(R.id.building_name)
        buildingAddressInput = findViewById(R.id.building_address)

        findViewById<Button>(R.id.profile_save).setOnClickListener { saveProfile() }
        findViewById<Button>(R.id.building_add).setOnClickListener { addBuilding() }

        loadProfile()
        loadBuildings()
    }

    private fun loadProfile() {
        scope.launch {
            val profile = database.userProfileDao().getProfile()
            withContext(Dispatchers.Main) {
                profile?.let {
                    profileFullNameInput.setText(it.fullName)
                    profileUniversityInput.setText(it.university)
                    profileHomeAddressInput.setText(it.homeAddress)
                }
            }
        }
    }

    private fun saveProfile() {
        val fullName = profileFullNameInput.text.toString().trim()
        val university = profileUniversityInput.text.toString().trim()
        val homeAddress = profileHomeAddressInput.text.toString().trim()

        if (fullName.isEmpty() || university.isEmpty()) {
            Toast.makeText(this, R.string.profile_required_fields, Toast.LENGTH_SHORT).show()
            return
        }

        scope.launch {
            val existing = database.userProfileDao().getProfile()
            val addressChanged = existing?.homeAddress != homeAddress
            // Если адрес изменился и точка выбрана долгим нажатием —
            // сохраняем её координаты сразу, минуя геокодинг адреса
            val savedPoint = if (addressChanged) longTapPoint else null
            if (savedPoint != null) longTapPoint = null

            val profile = UserProfile(
                id = 1,
                fullName = fullName,
                university = university,
                homeAddress = homeAddress,
                homeLatitude = savedPoint?.latitude
                    ?: if (!addressChanged) existing.homeLatitude else null,
                homeLongitude = savedPoint?.longitude
                    ?: if (!addressChanged) existing.homeLongitude else null
            )
            database.userProfileDao().insertOrUpdateProfile(profile)
            Toast.makeText(this@MainActivity, R.string.profile_saved, Toast.LENGTH_SHORT).show()
            loadMapMarkers()
        }
    }

    // ─── Корпуса вуза ──────────────────────────────────────────────────────

    private fun loadBuildings() {
        scope.launch {
            val buildings = database.universityBuildingDao().getAll()
            withContext(Dispatchers.Main) {
                buildingsContainer.removeAllViews()
                buildings.forEach { building ->
                    val row = LinearLayout(this@MainActivity).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        )
                        orientation = LinearLayout.HORIZONTAL
                    }
                    row.addView(
                    TextView(this@MainActivity).apply {
                        text = "🤓 ${building.name} — ${building.address}"
                        textSize = 12f
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    }
                )
                val removeButton = Button(this@MainActivity).apply {
                    text = "✕"
                    textSize = 12f
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                        setOnClickListener {
                            scope.launch {
                                database.universityBuildingDao().deleteById(building.id)
                                loadBuildings()
                                loadMapMarkers()
                            }
                        }
                    }
                    row.addView(removeButton)
                    buildingsContainer.addView(row)
                }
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

        // Если точка выбрана долгим нажатием — используем её точно,
        // иначе геокодируем введённый адрес
        val savedPoint = longTapPoint
        if (savedPoint != null) {
            longTapPoint = null
            scope.launch {
                database.universityBuildingDao().insert(
                    UniversityBuilding(
                        name = name,
                        address = address,
                        latitude = savedPoint.latitude,
                        longitude = savedPoint.longitude
                    )
                )
                withContext(Dispatchers.Main) {
                    buildingNameInput.setText("")
                    buildingAddressInput.setText("")
                    Toast.makeText(this@MainActivity, R.string.profile_building_added, Toast.LENGTH_SHORT).show()
                    loadBuildings()
                    loadMapMarkers()
                    moveCameraToPoint(savedPoint)
                }
            }
            return
        }

        geocodeAddressPrecise(address) { point ->
            if (point == null) {
                Toast.makeText(
                    this,
                    getString(R.string.route_not_found, address),
                    Toast.LENGTH_SHORT
                ).show()
                return@geocodeAddressPrecise
            }
            scope.launch {
                database.universityBuildingDao().insert(
                    UniversityBuilding(
                        name = name,
                        address = address,
                        latitude = point.latitude,
                        longitude = point.longitude
                    )
                )
                withContext(Dispatchers.Main) {
                    buildingNameInput.setText("")
                    buildingAddressInput.setText("")
                    Toast.makeText(this@MainActivity, R.string.profile_building_added, Toast.LENGTH_SHORT).show()
                    loadBuildings()
                    loadMapMarkers()
                    // Показываем новую метку: подводим камеру к ней
                    moveCameraToPoint(point)
                }
            }
        }
    }

    // ─── Места отдыха ────────────────────────────────────────────────────

    private fun setupRestPlaceInput() {
        restNameInput = findViewById(R.id.rest_name)
        restAddressInput = findViewById(R.id.rest_address)

        findViewById<Button>(R.id.rest_add).setOnClickListener {
            val name = restNameInput.text.toString().trim()
            val address = restAddressInput.text.toString().trim()

            if (name.isEmpty()) {
                Toast.makeText(this, R.string.rest_place_name_required, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            hideKeyboard()
            geocodeAddressAndAddRestPlace(name, address)
        }
    }

    private fun geocodeAddressAndAddRestPlace(name: String, address: String) {
        if (address.isEmpty()) {
            Toast.makeText(this, R.string.rest_place_address_hint, Toast.LENGTH_SHORT).show()
            return
        }

        // Если точка выбрана долгим нажатием — используем её точно,
        // иначе геокодируем введённый адрес
        val savedPoint = longTapPoint
        if (savedPoint != null) {
            longTapPoint = null
            scope.launch {
                database.restPlaceDao().insert(
                    RestPlace(name = name, address = address, latitude = savedPoint.latitude, longitude = savedPoint.longitude)
                )
                withContext(Dispatchers.Main) {
                    restNameInput.setText("")
                    restAddressInput.setText("")
                    Toast.makeText(this@MainActivity, R.string.rest_place_added, Toast.LENGTH_SHORT).show()
                    loadMapMarkers()
                    moveCameraToPoint(savedPoint)
                }
            }
            return
        }

        geocodeAddressPrecise(address) { point ->
            if (point == null) {
                Toast.makeText(
                    this,
                    getString(R.string.route_not_found, address),
                    Toast.LENGTH_SHORT
                ).show()
                return@geocodeAddressPrecise
            }
            scope.launch {
                database.restPlaceDao().insert(
                    RestPlace(name = name, address = address, latitude = point.latitude, longitude = point.longitude)
                )
                withContext(Dispatchers.Main) {
                    restNameInput.setText("")
                    restAddressInput.setText("")
                    Toast.makeText(this@MainActivity, R.string.rest_place_added, Toast.LENGTH_SHORT).show()
                    loadMapMarkers()
                    // Показываем новую метку: подводим камеру к ней
                    moveCameraToPoint(point)
                }
            }
        }
    }

    // ─── Маркеры на карте ────────────────────────────────────────────────

    private fun loadMapMarkers() {
        scope.launch {
            val profile = database.userProfileDao().getProfile()
            val buildings = database.universityBuildingDao().getAll()
            val restPlaces = database.restPlaceDao().getAll()

            withContext(Dispatchers.Main) {
                restCollection.clear()
                Log.d("MapKitDebug", "📍 Маркеры: дом=${profile != null}, корпусов=${buildings.size}, мест отдыха=${restPlaces.size}")

                // Домик — адрес места жительства
                profile?.let {
                    if (it.homeLatitude != null && it.homeLongitude != null) {
                        restCollection.addPlacemark().apply {
                            geometry = Point(it.homeLatitude, it.homeLongitude)
                            setIcon(
                                markerIcon(R.drawable.ic_home),
                                IconStyle().apply { scale = 1.2f }
                            )
                        }
                    } else if (it.homeAddress.isNotBlank()) {
                        // Адрес указан, но координат ещё нет — геокодируем и сохраняем
                        geocodeHomeAddress(it)
                    }
                }

                // Очки в очках — корпуса вуза
                buildings.forEach { building ->
                    restCollection.addPlacemark().apply {
                        geometry = Point(building.latitude, building.longitude)
                        setIcon(
                            markerIcon(R.drawable.ic_glasses),
                            IconStyle().apply { scale = 1.2f }
                        )
                    }
                }

                // Пальма — места отдыха
                restPlaces.forEach { place ->
                    restCollection.addPlacemark().apply {
                        geometry = Point(place.latitude, place.longitude)
                        setIcon(
                            markerIcon(R.drawable.ic_palm),
                            IconStyle().apply { scale = 1.2f }
                        )
                    }
                }
            }
        }
    }

    // Геокодируем адрес дома и сохраняем координаты в профиль
    private fun geocodeHomeAddress(profile: UserProfile) {
        geocodeAddressPrecise(profile.homeAddress) { point ->
            if (point != null) {
                scope.launch {
                    database.userProfileDao().insertOrUpdateProfile(
                        profile.copy(homeLatitude = point.latitude, homeLongitude = point.longitude)
                    )
                    withContext(Dispatchers.Main) {
                        loadMapMarkers()
                        // Показываем метку дома: подводим камеру к ней
                        moveCameraToPoint(point)
                    }
                }
            } else {
                Toast.makeText(
                    this,
                    getString(R.string.route_not_found, profile.homeAddress),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    // Геокодирование одного адреса: запрос + колбэк с координатой
    private data class GeocodeTask(
        val query: String,
        val onResolved: (Point) -> Unit
    )
}