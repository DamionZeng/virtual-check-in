package com.example.virtualcheckin.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.example.virtualcheckin.R
import com.example.virtualcheckin.util.CoordinateConverter
import kotlin.random.Random

class MockLocationService : Service() {

    private lateinit var locationManager: LocationManager
    private val handler = Handler(Looper.getMainLooper())
    private var mockGpsLocation: Location? = null
    private var mockNetworkLocation: Location? = null
    private var isMocking = false

    // Base coordinates (WGS-84) without jitter
    private var baseLatitude: Double = 0.0
    private var baseLongitude: Double = 0.0

    // Smooth transition state
    private var transitionStartLat: Double = 0.0
    private var transitionStartLng: Double = 0.0
    private var transitionTargetLat: Double = 0.0
    private var transitionTargetLng: Double = 0.0
    private var transitionStep: Int = 0
    private var isTransitioning = false
    private val transitionSteps = 30   // 30 steps × 100ms = 3 seconds
    private val transitionInterval = 100L  // ms per step

    private val mockTask = object : Runnable {
        override fun run() {
            if (isMocking && !isTransitioning) {
                updateMockLocation()
                handler.postDelayed(this, 1000)
            }
        }
    }

    /**
     * Smoothly interpolates coordinates from the starting location to the target
     * over ~3 seconds using an ease-out curve. Real GPS units never teleport
     * instantly, so this reduces the "instant jump" indicator.
     */
    private val transitionTask = object : Runnable {
        override fun run() {
            if (!isTransitioning || transitionStep >= transitionSteps) {
                // Transition complete — switch to normal jittered steady-state
                isTransitioning = false
                baseLatitude = transitionTargetLat
                baseLongitude = transitionTargetLng
                handler.removeCallbacks(mockTask)
                handler.post(mockTask)
                return
            }

            val fraction = transitionStep.toDouble() / transitionSteps
            // Ease-out (decelerating) curve — mimics natural arrival
            val eased = 1.0 - (1.0 - fraction) * (1.0 - fraction)
            baseLatitude = transitionStartLat + (transitionTargetLat - transitionStartLat) * eased
            baseLongitude = transitionStartLng + (transitionTargetLng - transitionStartLng) * eased

            updateMockLocation()
            transitionStep++
            handler.postDelayed(this, transitionInterval)
        }
    }

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        startForeground(1, createNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val lat = intent?.getDoubleExtra("lat", 0.0) ?: 0.0
        val lng = intent?.getDoubleExtra("lng", 0.0) ?: 0.0
        val action = intent?.action

        if (action == "STOP") {
            stopMocking()
            stopSelf()
        } else if (lat != 0.0 && lng != 0.0) {
            startMocking(lat, lng)
        }

        return START_NOT_STICKY
    }

    private fun startMocking(lat: Double, lng: Double) {
        val (wgsLat, wgsLng) = CoordinateConverter.gcj02ToWgs84(lat, lng)

        // Capture a reasonable starting point for smooth transition.
        // Try the last known GPS location first; fall back to a point ~500m
        // away from the target so the transition path is non-trivial.
        val startLoc = getStartLocation(wgsLat, wgsLng)
        transitionStartLat = startLoc.first
        transitionStartLng = startLoc.second
        transitionTargetLat = wgsLat
        transitionTargetLng = wgsLng
        transitionStep = 0

        val baseLocation = { provider: String ->
            Location(provider).apply {
                latitude = transitionStartLat
                longitude = transitionStartLng
                time = System.currentTimeMillis()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
                    elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                }
            }
        }

        mockGpsLocation = baseLocation(LocationManager.GPS_PROVIDER)
        mockNetworkLocation = baseLocation(LocationManager.NETWORK_PROVIDER)

        try {
            enableProvider(LocationManager.GPS_PROVIDER)
            enableProvider(LocationManager.NETWORK_PROVIDER)
            // Immediately inject the start position once so that
            // getLastKnownLocation is pre-warmed with our mock,
            // preventing a brief window where the real position is readable.
            updateMockLocation()
            isMocking = true
            isTransitioning = true
            handler.post(transitionTask)
        } catch (e: SecurityException) {
            isMocking = false
        }
    }

    /**
     * Determine a plausible start location for the transition.
     * Uses the last known GPS location (which is the real position before mock)
     * if available and non-zero; otherwise picks a point ~500m from the target.
     */
    private fun getStartLocation(targetLat: Double, targetLng: Double): Pair<Double, Double> {
        try {
            val lastGps = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            if (lastGps != null && lastGps.latitude != 0.0 && lastGps.longitude != 0.0) {
                return lastGps.latitude to lastGps.longitude
            }
        } catch (e: SecurityException) {}
        // Fallback: offset ~500m from target so the transition has visible movement
        val offsetDeg = 0.0045  // ≈ 500m in latitude
        return (targetLat - offsetDeg) to (targetLng - offsetDeg)
    }

    private fun enableProvider(provider: String) {
        try {
            locationManager.setTestProviderEnabled(provider, true)
        } catch (e: IllegalArgumentException) {
            // Provider might not exist, try adding it (e.g. emulator)
            try {
                locationManager.addTestProvider(
                    provider,
                    false, false, false, false,
                    true, true, true,
                    android.location.Criteria.POWER_LOW,
                    android.location.Criteria.ACCURACY_FINE
                )
                locationManager.setTestProviderEnabled(provider, true)
            } catch (e2: SecurityException) {
                throw e2  // re-throw to outer handler
            } catch (e2: Exception) {}
        }
    }

    private fun updateMockLocation() {
        mockGpsLocation?.let { injectLocationWithJitter(it) }
        mockNetworkLocation?.let { injectLocationWithJitter(it) }
    }

    /**
     * Inject a location with realistic jitter applied:
     * - Coordinates: ±1~5m random drift on each update (lat: ±0.00001~0.00005 deg)
     * - Accuracy: real GPS fluctuates 3~10m, not a fixed 1m
     * - Altitude: real GPS reports a non-zero value with small variance
     *
     * These subtle variations make the mock location harder to distinguish
     * from a real GPS signal compared to a perfectly static coordinate.
     */
    private fun injectLocationWithJitter(loc: Location) {
        // Coordinate jitter: ~1~5 meters in random direction
        // 0.00001 degree ≈ 1.1m at the equator
        val latOffset = Random.nextDouble(-0.00005, 0.00005)
        val lngOffset = Random.nextDouble(-0.00005, 0.00005)

        loc.latitude = baseLatitude + latOffset
        loc.longitude = baseLongitude + lngOffset

        // Accuracy disguise: outdoor GPS typically reports 3.0~10.0m
        val accuracyBase = Random.nextDouble(3.0, 10.0)
        // Occasionally spike a little higher (10~15m) to mimic signal fluctuation
        val accuracy = if (Random.nextInt(100) < 15) {
            Random.nextDouble(10.0, 15.0)
        } else {
            accuracyBase
        }
        loc.accuracy = accuracy.toFloat()

        // Altitude: most populated areas in China are 0~500m,
        // with small per-second variance like real barometric altimeter
        val altVariation = Random.nextDouble(-1.5, 1.5)
        loc.altitude = 50.0 + altVariation

        loc.time = System.currentTimeMillis()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            loc.elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        }
        try {
            locationManager.setTestProviderLocation(loc.provider!!, loc)
        } catch (e: Exception) {}
    }

    private fun stopMocking() {
        isMocking = false
        isTransitioning = false
        handler.removeCallbacks(mockTask)
        handler.removeCallbacks(transitionTask)

        // Disable both providers
        disableProvider(LocationManager.GPS_PROVIDER)
        disableProvider(LocationManager.NETWORK_PROVIDER)

        // Clear test state on API 33+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clearProviderState(LocationManager.GPS_PROVIDER)
            clearProviderState(LocationManager.NETWORK_PROVIDER)
        }

        // Request real GPS fix to wake up hardware
        try {
            locationManager.requestSingleUpdate(
                LocationManager.GPS_PROVIDER,
                { /* trigger real GPS */ },
                Looper.getMainLooper()
            )
        } catch (e: Exception) {}
    }

    private fun disableProvider(provider: String) {
        try {
            locationManager.setTestProviderEnabled(provider, false)
        } catch (e: Exception) {}
    }

    private fun clearProviderState(provider: String) {
        try {
            locationManager.clearTestProviderEnabled(provider)
            locationManager.clearTestProviderLocation(provider)
        } catch (e: Exception) {}
    }

    private fun createNotification(): Notification {
        val channelId = "service_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId, "Service",
                NotificationManager.IMPORTANCE_LOW
            )
            channel.setSound(null, null)
            channel.enableVibration(false)
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }

        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("位置服务")
            .setContentText("正在运行")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopMocking()
        super.onDestroy()
    }
}
