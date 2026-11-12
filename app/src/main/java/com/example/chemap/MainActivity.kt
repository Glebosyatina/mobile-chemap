package com.example.chemap

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.yandex.mapkit.Animation
import com.yandex.mapkit.MapKitFactory
import com.yandex.mapkit.geometry.Point
import com.yandex.mapkit.location.Location
import com.yandex.mapkit.map.CameraPosition
import com.yandex.mapkit.mapview.MapView
import com.yandex.mapkit.user_location.UserLocationLayer
import com.yandex.mapkit.location.LocationListener
import com.yandex.mapkit.location.LocationStatus
import java.lang.ref.WeakReference


class MainActivity : ComponentActivity() {

    private val CHEREPOVETS_POINT = Point(59.1269, 37.9099)
    private val CHEREPOVETS_ZOOM = 13.0f

    private lateinit var mapView: MapView

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        // Проверяем, предоставлены ли разрешения на локацию
        val fineLocationGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarseLocationGranted = permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true

        if (fineLocationGranted || coarseLocationGranted) {
            // Разрешения получены, можно включать слой локации
            enableUserLocationLayer()
        } else {
            // Пользователь отказал. Можно показать объяснение или оставить карту без локации.
        }
    }

    private lateinit var userLocationLayer: UserLocationLayer

    override fun onCreate(savedInstanceState: Bundle?) {

        super.onCreate(savedInstanceState)
        MapKitFactory.setApiKey(BuildConfig.MAPKIT_API_KEY)

        MapKitFactory.initialize(this);
        setContentView(R.layout.main_activity);
        mapView = findViewById(R.id.mapview)

        //проверяем доступы для отображения текущего местоположения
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

    }

    override fun onStart() {
        super.onStart()
        MapKitFactory.getInstance().onStart()
        mapView.onStart()
    }

    override fun onStop() {
        mapView.onStop()
        MapKitFactory.getInstance().onStop()
        super.onStop()
    }


    private fun enableUserLocationLayer() {
        // Создаём слой, привязанный к окну карты
        userLocationLayer = MapKitFactory.getInstance()
            .createUserLocationLayer(mapView.mapWindow)

        // Включаем видимость метки пользователя
        userLocationLayer.setVisible(true)

        zoomToUserLocation()

        // Опционально: включаем режим направления (стрелка поворачивается по курсу)
        userLocationLayer.isHeadingModeActive = true

        // Опционально: автоматический зум на местоположение при первом отображении
        //userLocationLayer.setAutoZoomEnabled(true)
    }

    private fun zoomToUserLocation() {
        // Убедимся, что слой создан
        if (!::userLocationLayer.isInitialized) return

        val locationListener = object : LocationListener {
            override fun onLocationUpdated(location: Location) {
                // Обработка полученной локации
                val cameraPosition = userLocationLayer.cameraPosition()
                if (cameraPosition != null) {
                    // Принудительно перемещаем карту. Зум можно скорректировать.
                    mapView.map.move(
                        cameraPosition,
                        Animation(Animation.Type.SMOOTH, 1f),
                        null
                    )
                }
            }

            override fun onLocationStatusUpdated(locationStatus: LocationStatus) {
                // Проверяем, доступна ли геолокация
                if (locationStatus == LocationStatus.NOT_AVAILABLE) {
                    // Геолокация недоступна — центрируем карту на Череповце
                    mapView.map.move(
                        CameraPosition(CHEREPOVETS_POINT, CHEREPOVETS_ZOOM, 0.0f, 0.0f),
                        Animation(Animation.Type.SMOOTH, 1f),
                        null
                    )
                }
            }
        }

        MapKitFactory.getInstance().createLocationManager().requestSingleUpdate(
            WeakReference(locationListener)
        )
    }

}
