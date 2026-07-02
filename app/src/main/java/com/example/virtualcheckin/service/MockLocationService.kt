package com.example.virtualcheckin.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.app.NotificationCompat
import com.example.virtualcheckin.util.CoordinateConverter
import java.util.Random as JRandom
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Gaussian RNG (kotlin.random.Random has no nextGaussian). */
private val gaussianRandom = JRandom()
private fun nextGaussian(): Double = gaussianRandom.nextGaussian()

class MockLocationService : Service() {

    private val tag = "MockLocationSvc"

    private lateinit var locationManager: LocationManager
    private val handler = Handler(Looper.getMainLooper())
    private var isMocking = false
    private var injectCount = 0

    // Reflectively cached method to hide mock provider flag
    private var setIsFromMockProviderMethod: java.lang.reflect.Method? = null

    // Floating overlay
    private var windowManager: WindowManager? = null
    private var floatingView: View? = null
    private var floatingParams: WindowManager.LayoutParams? = null

    // ---- Stable position state ----
    // Near-stationary position with sub-meter jitter to mimic real GPS noise.
    // This avoids "weak signal" warnings and location jumps that apps flag.

    /** Current GPS provider position (WGS-84) */
    private var gpsLat: Double = 0.0
    private var gpsLng: Double = 0.0
    /** Network provider position (WGS-84) — small persistent offset from GPS */
    private var netLat: Double = 0.0
    private var netLng: Double = 0.0
    /** Passive provider position */
    private var passiveLat: Double = 0.0
    private var passiveLng: Double = 0.0

    /** Stable bearing & altitude */
    private var currentBearing: Float = 0f
    private var currentAltitude: Double = 50.0

    // Base coordinates (WGS-84) — the target check-in location
    private var baseLatitude: Double = 0.0
    private var baseLongitude: Double = 0.0

    // Fixed Network-provider offset (set once at start, in degrees).
    // Keeps Network ~12m away from GPS at a stable direction — typical
    // real-world GPS-vs-Network discrepancy. Prevents the two providers from
    // drifting independently, which fused-location clients can detect.
    private var netOffsetLat: Double = 0.0
    private var netOffsetLng: Double = 0.0

    // Injection interval: 1 second matches the natural GPS update cadence.
    // - Faster rates (e.g. 200ms) cause jitter apps may flag as suspicious.
    // - Slower rates (>2s) let the location go stale and trigger "weak signal".
    private val mockIntervalMs = 1000L

    private val mockTask = object : Runnable {
        override fun run() {
            if (isMocking) {
                updateMockLocation()
                // Slight timing jitter to avoid perfectly periodic cadence
                val jitter = Random.nextLong(-80, 80)
                handler.postDelayed(this, mockIntervalMs + jitter)
            }
        }
    }

    // Passive provider listener — keeps the passive pipeline active so apps
    // using passive location updates receive our mock positions.
    private var passiveListener: LocationListener? = null

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        Log.d(tag, "onCreate: service created")

        try {
            setIsFromMockProviderMethod = Location::class.java.getMethod(
                "setIsFromMockProvider", Boolean::class.javaPrimitiveType!!
            )
            Log.d(tag, "setIsFromMockProvider method available (API<31)")
        } catch (e: Exception) {
            Log.w(tag, "setIsFromMockProvider NOT available (API>=31): ${e.message}")
        }

        // 检查是否被选为模拟位置应用
        val isDev = isDeveloperModeEnabled()
        Log.d(tag, "onCreate: developer mode=$isDev, package=${packageName}")
        if (!isDev) {
            Log.e(tag, "onCreate: 开发者选项未开启，mock 将无法注入！")
        }

        startForeground(1, createNotification())
    }

    /** 检查当前应用是否被选为系统的模拟位置应用 */
    private fun isDeveloperModeEnabled(): Boolean {
        return try {
            Settings.Secure.getInt(contentResolver, Settings.Secure.DEVELOPMENT_SETTINGS_ENABLED) == 1
        } catch (e: Exception) {
            false
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val lat = intent?.getDoubleExtra("lat", 0.0) ?: 0.0
        val lng = intent?.getDoubleExtra("lng", 0.0) ?: 0.0
        val action = intent?.action

        Log.d(tag, "onStartCommand: action=$action, lat=$lat, lng=$lng")

        if (action == "STOP") {
            stopMocking()
            stopSelf()
        } else if (lat != 0.0 && lng != 0.0) {
            startMocking(lat, lng)
        }

        return START_NOT_STICKY
    }

    private fun startMocking(lat: Double, lng: Double) {
        Log.i(tag, "startMocking: gcj02($lat,$lng)")
        MockState.setInjecting()
        val (wgsLat, wgsLng) = CoordinateConverter.gcj02ToWgs84(lat, lng)
        Log.i(tag, "startMocking: wgs84($wgsLat,$wgsLng)")

        baseLatitude = wgsLat
        baseLongitude = wgsLng

        // GPS: exactly on target
        gpsLat = wgsLat
        gpsLng = wgsLng

        // Network: fixed ~12m offset at a random direction (set once, stable).
        val netOffsetMeters = 12.0
        val netOffsetAngle = Random.nextDouble(0.0, 2 * Math.PI)
        netOffsetLat = netOffsetMeters / 111320.0 * cos(netOffsetAngle)
        netOffsetLng = netOffsetMeters / (111320.0 * cos(Math.toRadians(wgsLat))) * sin(netOffsetAngle)
        netLat = wgsLat + netOffsetLat
        netLng = wgsLng + netOffsetLng

        // Passive mirrors GPS
        passiveLat = wgsLat
        passiveLng = wgsLng

        currentBearing = Random.nextDouble(0.0, 360.0).toFloat()
        currentAltitude = Random.nextDouble(40.0, 70.0)

        try {
            enableProvider(LocationManager.GPS_PROVIDER)
            enableProvider(LocationManager.NETWORK_PROVIDER)
            // 注：不 enable PASSIVE_PROVIDER，它是被动接收其他 provider 位置的，
            // 不需要主动注入。主动给 passive 注入会报 IllegalArgumentException。

            registerPassiveListener()
            showFloatingOverlay()

            injectInitialMockLocations()

            isMocking = true
            injectCount = 0
            Log.i(tag, "startMocking: SUCCESS, mock 已启动，开始周期注入")
            MockState.setActive()

            // Single-threaded injection on the main looper. The previous design
            // ran two concurrent injection tasks (main + background) that raced
            // on shared position fields, producing corrupted coordinates that
            // apps rejected as invalid / "no location".
            handler.post(mockTask)
        } catch (e: SecurityException) {
            Log.e(tag, "startMocking: SecurityException — 未选择模拟位置应用！${e.message}")
            isMocking = false
            MockState.setFailed()
        }
    }

    // ---- Floating overlay ----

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

    // ---- Passive listener ----

    private fun registerPassiveListener() {
        try {
            passiveListener = LocationListener { /* prime the pipeline */ }
            locationManager.requestLocationUpdates(
                LocationManager.PASSIVE_PROVIDER,
                0L, 0f,
                passiveListener!!,
                Looper.getMainLooper()
            )
        } catch (e: Exception) {}
    }

    private fun unregisterPassiveListener() {
        passiveListener?.let {
            try { locationManager.removeUpdates(it) } catch (e: Exception) {}
        }
        passiveListener = null
    }

    // ---- Provider management ----

    private fun enableProvider(provider: String) {
        // 先清理可能残留的 test provider（上次 Service 退出未清理干净的情况）
        try { locationManager.removeTestProvider(provider) } catch (_: Exception) {}
        try {
            // 重新添加 test provider，确保状态干净
            locationManager.addTestProvider(
                provider,
                false, false, false, false,
                true, true, true,
                android.location.Criteria.POWER_LOW,
                android.location.Criteria.ACCURACY_FINE
            )
            locationManager.setTestProviderEnabled(provider, true)
            Log.d(tag, "enableProvider($provider): addTestProvider + setEnabled OK")
        } catch (e: SecurityException) {
            Log.e(tag, "enableProvider($provider): SecurityException — 未选择模拟位置应用！")
            throw e
        } catch (e: Exception) {
            Log.e(tag, "enableProvider($provider): 失败 ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun disableProvider(provider: String) {
        try { locationManager.setTestProviderEnabled(provider, false) } catch (e: Exception) {}
    }

    private fun clearProviderState(provider: String) {
        try {
            locationManager.clearTestProviderEnabled(provider)
            locationManager.clearTestProviderLocation(provider)
        } catch (e: Exception) {}
    }

    // ---- Stable position jitter ----

    /**
     * Apply a tiny, realistic jitter to the position — mimicking the natural
     * noise floor of a real stationary GPS fix (sub-meter). The position
     * always stays within ~2m of the base target, so apps see a stable,
     * believable fix instead of a drifting or jumping location.
     *
     * Design choices vs. the old random-walk implementation:
     *  - No momentum/drift: position reverts to base every tick (mean = base).
     *  - Jitter magnitude (~1m) matches real stationary GPS noise.
     *  - Network jitter is slightly larger than GPS, as in the real world,
     *    but always anchored to its fixed offset so it never drifts away.
     *  - Single-threaded: no data races on shared position fields.
     *  - speed = 0: a checking-in user is stationary; reporting non-zero
     *    speed while the position barely moves is a detectable contradiction.
     */
    private fun applyJitter() {
        // GPS: ±0.8m Gaussian noise around base (σ ≈ 0.8m, realistic fix noise)
        val gpsJitterMeters = nextGaussian() * 0.8
        val gpsAngle = Random.nextDouble(0.0, 2 * Math.PI)
        gpsLat = baseLatitude + (gpsJitterMeters * cos(gpsAngle)) / 111320.0
        gpsLng = baseLongitude + (gpsJitterMeters * sin(gpsAngle)) /
                (111320.0 * cos(Math.toRadians(baseLatitude)))

        // Network: base + fixed offset ± 1.5m noise
        val netJitterMeters = nextGaussian() * 1.5
        val netAngle = Random.nextDouble(0.0, 2 * Math.PI)
        netLat = baseLatitude + netOffsetLat + (netJitterMeters * cos(netAngle)) / 111320.0
        netLng = baseLongitude + netOffsetLng + (netJitterMeters * sin(netAngle)) /
                (111320.0 * cos(Math.toRadians(baseLatitude)))

        // Passive: mirrors GPS with tiny extra noise
        val passiveJitterMeters = nextGaussian() * 0.3
        val passiveAngle = Random.nextDouble(0.0, 2 * Math.PI)
        passiveLat = baseLatitude + (passiveJitterMeters * cos(passiveAngle)) / 111320.0
        passiveLng = baseLongitude + (passiveJitterMeters * sin(passiveAngle)) /
                (111320.0 * cos(Math.toRadians(baseLatitude)))

        // Bearing: very slow drift (±1°)
        currentBearing = (currentBearing + nextGaussian().toFloat() * 1f + 360f) % 360f

        // Altitude: very slow drift
        currentAltitude += nextGaussian() * 0.1
        currentAltitude = currentAltitude.coerceIn(40.0, 70.0)
    }

    // ---- Location injection ----

    private fun injectInitialMockLocations() {
        // Inject a few times to establish the position quickly so apps
        // requesting an immediate fix see a fresh mock location.
        // 只注入 GPS 和 Network，Passive 是被动接收的不需要主动注入。
        repeat(3) {
            injectLocation(LocationManager.GPS_PROVIDER, gpsLat, gpsLng)
            injectLocation(LocationManager.NETWORK_PROVIDER, netLat, netLng)
        }
    }

    private fun updateMockLocation() {
        applyJitter()
        injectLocation(LocationManager.GPS_PROVIDER, gpsLat, gpsLng)
        injectLocation(LocationManager.NETWORK_PROVIDER, netLat, netLng)
    }

    /**
     * Inject a location with provider-specific characteristics.
     *
     * Stability is critical: apps compare consecutive fixes for consistency.
     * The previous implementation randomized accuracy/satellites/HDOP on every
     * tick, which made fixes look noisy and inconsistent — triggering "weak
     * signal" warnings. We now use tight, realistic ranges.
     *
     * GPS: accuracy 3-5m, ~11 satellites, HDOP ~1.0, speed 0 (stationary)
     * Network: accuracy 15-25m, no altitude/bearing/speed
     * Passive: mirrors GPS
     */
    private fun injectLocation(provider: String, lat: Double, lng: Double) {
        // Guard against NaN/Infinity from any unforeseen race — never inject
        // an invalid coordinate, which would make apps drop the fix entirely.
        if (!lat.isFinite() || !lng.isFinite()) return

        val now = System.currentTimeMillis()
        val elapsedNanos = SystemClock.elapsedRealtimeNanos()

        val loc = Location(provider).apply {
            latitude = lat
            longitude = lng
            time = now
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
                elapsedRealtimeNanos = elapsedNanos
            }
        }

        when (provider) {
            LocationManager.GPS_PROVIDER -> {
                // Tight, realistic GPS fix. Stable accuracy + satellite count
                // so consecutive fixes look consistent to apps.
                loc.accuracy = Random.nextDouble(3.0, 5.0).toFloat()
                loc.altitude = currentAltitude + nextGaussian() * 0.5
                loc.bearing = currentBearing
                loc.speed = 0f  // stationary check-in
                loc.extras = Bundle().apply {
                    putInt("satellites", Random.nextInt(10, 13))
                    putFloat("hdop", Random.nextFloat() * 0.4f + 0.8f)   // 0.8-1.2
                    putFloat("vdop", Random.nextFloat() * 0.5f + 1.0f)   // 1.0-1.5
                }
            }
            LocationManager.NETWORK_PROVIDER -> {
                // Network: lower accuracy, less metadata — as in the real world.
                loc.accuracy = Random.nextDouble(15.0, 25.0).toFloat()
                loc.altitude = 0.0
                loc.bearing = 0f
                loc.speed = 0f
            }
            LocationManager.PASSIVE_PROVIDER -> {
                // Passive mirrors GPS characteristics.
                loc.accuracy = Random.nextDouble(3.0, 5.0).toFloat()
                loc.altitude = currentAltitude + nextGaussian() * 0.5
                loc.bearing = currentBearing
                loc.speed = 0f
                loc.extras = Bundle().apply {
                    putInt("satellites", Random.nextInt(10, 13))
                }
            }
        }

        // Hide mock provider flag via reflection (works on API < 31).
        try {
            setIsFromMockProviderMethod?.invoke(loc, false)
        } catch (e: Exception) {}

        try {
            locationManager.setTestProviderLocation(provider, loc)
            injectCount++
            // 每 5 次记录一次 GPS 注入状态，避免日志刷屏
            if (provider == LocationManager.GPS_PROVIDER && injectCount % 5 == 0) {
                Log.d(tag, "inject #$injectCount $provider ($lat,$lng) acc=${loc.accuracy} OK")
            }
        } catch (e: SecurityException) {
            Log.e(tag, "inject $provider: SecurityException — ${e.message}")
        } catch (e: Exception) {
            Log.e(tag, "inject $provider: ${e.javaClass.simpleName} — ${e.message}")
        }
    }

    // ---- Stop ----

    private fun stopMocking() {
        Log.i(tag, "stopMocking: 停止 mock，共注入 $injectCount 次")
        isMocking = false
        MockState.setIdle()
        handler.removeCallbacks(mockTask)

        unregisterPassiveListener()
        hideFloatingOverlay()

        // 彻底移除 test provider，避免残留状态污染下次启动
        // 只清理 GPS 和 Network（Passive 未主动 enable）
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).forEach { p ->
            try { locationManager.setTestProviderEnabled(p, false) } catch (_: Exception) {}
            try { locationManager.removeTestProvider(p) } catch (_: Exception) {}
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clearProviderState(LocationManager.GPS_PROVIDER)
            clearProviderState(LocationManager.NETWORK_PROVIDER)
        }

        try {
            locationManager.requestSingleUpdate(
                LocationManager.GPS_PROVIDER,
                { /* trigger real GPS */ },
                Looper.getMainLooper()
            )
        } catch (e: Exception) {}
    }

    private fun createNotification(): Notification {
        val channelId = "mock_location_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId, "Mock Location Service",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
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
        super.onDestroy()
    }
}
