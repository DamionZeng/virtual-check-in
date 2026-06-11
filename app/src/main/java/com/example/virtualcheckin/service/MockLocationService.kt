package com.example.virtualcheckin.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.app.NotificationCompat
import com.example.virtualcheckin.R
import com.example.virtualcheckin.util.CoordinateConverter
import kotlin.math.abs
import kotlin.random.Random

class MockLocationService : Service() {

    private lateinit var locationManager: LocationManager
    private val handler = Handler(Looper.getMainLooper())
    private var mockGpsLocation: Location? = null
    private var mockNetworkLocation: Location? = null
    private var mockPassiveLocation: Location? = null
    private var isMocking = false
    private var gnssCallback: GnssStatus.Callback? = null
    private var lastMockInjectTime = 0L

    // Background thread for high-frequency injection
    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    // Passive provider listener — keeps mock data flowing through the system pipeline
    private var passiveListener: LocationListener? = null

    // Reflectively cached method to hide mock provider flag
    private var setIsFromMockProviderMethod: java.lang.reflect.Method? = null

    // Floating overlay (悬浮窗) — critical for keeping the service alive
    // at high priority across all apps (like V-Go does)
    private var windowManager: WindowManager? = null
    private var floatingView: View? = null
    private var floatingParams: WindowManager.LayoutParams? = null

    // Base coordinates (WGS-84) without jitter
    private var baseLatitude: Double = 0.0
    private var baseLongitude: Double = 0.0

    // Main thread injection interval
    private val mockIntervalMs = 500L
    // Background thread injection interval (more aggressive)
    private val bgMockIntervalMs = 200L

    private val mockTask = object : Runnable {
        override fun run() {
            if (isMocking) {
                updateMockLocation()
                handler.postDelayed(this, mockIntervalMs)
            }
        }
    }

    private val bgMockTask = object : Runnable {
        override fun run() {
            if (isMocking) {
                updateMockLocation()
                backgroundHandler?.postDelayed(this, bgMockIntervalMs)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager

        backgroundThread = HandlerThread("MockLocationBg").apply { start() }
        backgroundHandler = Handler(backgroundThread!!.looper)

        try {
            setIsFromMockProviderMethod = Location::class.java.getMethod(
                "setIsFromMockProvider", Boolean::class.javaPrimitiveType!!
            )
        } catch (e: Exception) {}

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

        baseLatitude = wgsLat
        baseLongitude = wgsLng

        val baseLocation = { provider: String ->
            Location(provider).apply {
                latitude = wgsLat
                longitude = wgsLng
                accuracy = 5.0f
                bearing = Random.nextFloat() * 360f
                speed = Random.nextFloat() * 2f
                time = System.currentTimeMillis()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
                    elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                }
                extras = Bundle().apply {
                    putInt("satellites", Random.nextInt(8, 22))
                    putFloat("hdop", Random.nextFloat() * 2f + 0.5f)
                    putFloat("vdop", Random.nextFloat() * 3f + 1f)
                }
            }
        }

        mockGpsLocation = baseLocation(LocationManager.GPS_PROVIDER)
        mockNetworkLocation = baseLocation(LocationManager.NETWORK_PROVIDER)
        mockPassiveLocation = baseLocation(LocationManager.PASSIVE_PROVIDER)

        try {
            enableProvider(LocationManager.GPS_PROVIDER)
            enableProvider(LocationManager.NETWORK_PROVIDER)
            enableProvider(LocationManager.PASSIVE_PROVIDER)

            registerPassiveListener()

            // CRITICAL: Show floating overlay BEFORE starting injection.
            // This ensures the service runs at high priority even when user
            // switches to other apps (WeLink, etc.). This is how V-Go works.
            showFloatingOverlay()

            injectInitialMockLocations()

            isMocking = true
            registerGnssCallback()

            handler.post(mockTask)
            backgroundHandler?.post(bgMockTask)
        } catch (e: SecurityException) {
            isMocking = false
        }
    }

    /**
     * Create and show a draggable floating overlay on top of all other apps.
     *
     * This is the KEY mechanism that makes mock location work across apps:
     * - Keeps the service process at high priority (not killed/throttled by Android)
     * - Visible indicator that mock location is active (like V-Go's lock icon)
     * - Uses TYPE_APPLICATION_OVERLAY which requires SYSTEM_ALERT_WINDOW permission
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingOverlay() {
        if (!Settings.canDrawOverlays(this)) return

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        floatingParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 200
        }

        // Build floating overlay UI: circular container + lock icon
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(8, 8, 8, 8)
            setBackgroundResource(android.R.drawable.toast_frame)
        }

        val iconSize = (56 * resources.displayMetrics.density).toInt()
        val lockIcon = ImageView(this).apply {
            setImageResource(android.R.drawable.ic_lock_idle_lock)
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            alpha = 0.85f
        }

        layout.addView(lockIcon)
        floatingView = layout

        // Make the overlay draggable (same as V-Go behavior)
        var lastX = 0f
        var lastY = 0f
        var initialX = 0
        var initialY = 0

        floatingView!!.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = event.rawX
                    lastY = event.rawY
                    initialX = floatingParams!!.x
                    initialY = floatingParams!!.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - lastX).toInt()
                    val dy = (event.rawY - lastY).toInt()
                    floatingParams!!.x = initialX + dx
                    floatingParams!!.y = initialY + dy
                    windowManager?.updateViewLayout(floatingView, floatingParams!!)
                    true
                }
                else -> false
            }
        }

        try {
            windowManager?.addView(floatingView, floatingParams)
        } catch (e: Exception) {}
    }

    private fun hideFloatingOverlay() {
        try {
            floatingView?.let { windowManager?.removeView(it) }
        } catch (e: Exception) {}
        floatingView = null
        floatingParams = null
        windowManager = null
    }

    private fun registerPassiveListener() {
        try {
            passiveListener = LocationListener { /* prime the pipeline */ }
            locationManager.requestLocationUpdates(
                LocationManager.PASSIVE_PROVIDER,
                0L,
                0f,
                passiveListener!!,
                Looper.getMainLooper()
            )
        } catch (e: Exception) {}
    }

    private fun unregisterPassiveListener() {
        passiveListener?.let {
            try {
                locationManager.removeUpdates(it)
            } catch (e: Exception) {}
        }
        passiveListener = null
    }

    private fun injectInitialMockLocations() {
        mockGpsLocation?.let { injectLocation(it) }
        mockNetworkLocation?.let { injectLocation(it) }
        mockPassiveLocation?.let { injectLocation(it) }
    }

    private fun registerGnssCallback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                gnssCallback = object : GnssStatus.Callback() {
                    override fun onStarted() {
                        handler.post { updateMockLocation() }
                        backgroundHandler?.post { updateMockLocation() }
                    }

                    override fun onStopped() {}

                    override fun onFirstFix(ttffMillis: Int) {
                        handler.post {
                            updateMockLocation()
                            updateMockLocation()
                        }
                        backgroundHandler?.post {
                            updateMockLocation()
                            updateMockLocation()
                        }
                    }

                    override fun onSatelliteStatusChanged(status: GnssStatus) {
                        if (isMocking && status.satelliteCount > 0) {
                            handler.post { updateMockLocation() }
                            backgroundHandler?.post { updateMockLocation() }
                        }
                    }
                }
                locationManager.registerGnssStatusCallback(gnssCallback!!, handler)
            } catch (e: Exception) {}
        }
    }

    private fun unregisterGnssCallback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && gnssCallback != null) {
            try {
                locationManager.unregisterGnssStatusCallback(gnssCallback!!)
            } catch (e: Exception) {}
            gnssCallback = null
        }
    }

    private fun enableProvider(provider: String) {
        try {
            locationManager.setTestProviderEnabled(provider, true)
        } catch (e: IllegalArgumentException) {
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
                throw e2
            } catch (e2: Exception) {}
        }
    }

    private fun updateMockLocation() {
        lastMockInjectTime = System.currentTimeMillis()
        mockGpsLocation?.let { injectLocation(it) }
        mockNetworkLocation?.let { injectLocation(it) }
        mockPassiveLocation?.let { injectLocation(it) }
    }

    private fun injectLocation(loc: Location) {
        val latOffset = Random.nextDouble(-0.00005, 0.00005)
        val lngOffset = Random.nextDouble(-0.00005, 0.00005)

        loc.latitude = baseLatitude + latOffset
        loc.longitude = baseLongitude + lngOffset

        val accuracyBase = Random.nextDouble(3.0, 10.0)
        val accuracy = if (Random.nextInt(100) < 15) {
            Random.nextDouble(10.0, 15.0)
        } else {
            accuracyBase
        }
        loc.accuracy = accuracy.toFloat()

        val altVariation = Random.nextDouble(-1.5, 1.5)
        loc.altitude = 50.0 + altVariation

        loc.bearing = Random.nextFloat() * 360f
        loc.speed = Random.nextFloat() * 2f

        val extras = loc.extras ?: Bundle()
        extras.putInt("satellites", Random.nextInt(8, 22))
        loc.extras = extras

        loc.time = System.currentTimeMillis()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            loc.elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        }

        // Hide mock provider flag so Google Play Services doesn't filter it out
        try {
            setIsFromMockProviderMethod?.invoke(loc, false)
        } catch (e: Exception) {}

        try {
            locationManager.setTestProviderLocation(loc.provider!!, loc)
        } catch (e: Exception) {}
    }

    private fun stopMocking() {
        isMocking = false
        handler.removeCallbacks(mockTask)
        backgroundHandler?.removeCallbacks(bgMockTask)

        unregisterGnssCallback()
        unregisterPassiveListener()

        // Hide floating overlay first (before disabling providers)
        hideFloatingOverlay()

        disableProvider(LocationManager.GPS_PROVIDER)
        disableProvider(LocationManager.NETWORK_PROVIDER)
        disableProvider(LocationManager.PASSIVE_PROVIDER)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clearProviderState(LocationManager.GPS_PROVIDER)
            clearProviderState(LocationManager.NETWORK_PROVIDER)
            clearProviderState(LocationManager.PASSIVE_PROVIDER)
        }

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
        val channelId = "mock_location_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId, "Mock Location Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }

        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("模拟定位中")
            .setContentText("当前正在模拟地理位置")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopMocking()
        backgroundThread?.quitSafely()
        backgroundThread = null
        backgroundHandler = null
        super.onDestroy()
    }
}
