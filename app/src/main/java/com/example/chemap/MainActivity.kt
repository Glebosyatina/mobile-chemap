package com.example.chemap

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.yandex.mapkit.Animation
import com.yandex.mapkit.MapKitFactory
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
import com.yandex.mapkit.mapview.MapView
import com.yandex.mapkit.user_location.UserLocationLayer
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

    // Переменные для логики возврата камеры
    private var latestLocation: Location? = null
    private var isUserInteracting = false
    private val idleHandler = Handler(Looper.getMainLooper())

    private val returnToUserRunnable = Runnable {
        Log.d("MapKitDebug", "⏱️ Прошло 10 секунд бездействия. Снимаем блокировку и возвращаем камеру.")
        isUserInteracting = false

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

                if (!isUserInteracting) {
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
}