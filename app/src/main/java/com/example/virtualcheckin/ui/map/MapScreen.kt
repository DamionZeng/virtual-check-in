package com.example.virtualcheckin.ui.map

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapView
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.Marker
import com.amap.api.maps.model.MarkerOptions
import com.amap.api.maps.model.MyLocationStyle
import com.amap.api.services.core.PoiItem
import com.amap.api.services.poisearch.PoiResult
import com.amap.api.services.poisearch.PoiSearch
import com.example.virtualcheckin.service.MockLocationService
import com.example.virtualcheckin.service.MockState
import com.example.virtualcheckin.service.MockStatus

// ---- 搜索历史工具（SharedPreferences 持久化） ----
private object SearchHistory {
    private const val PREFS_NAME = "search_history"
    private const val KEY_HISTORY = "history"
    private const val DELIMITER = "\u0001" // 用不可见分隔符避免与搜索词冲突
    private const val MAX_SIZE = 10

    fun get(context: Context): List<String> {
        val stored = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_HISTORY, "") ?: ""
        return if (stored.isEmpty()) emptyList() else stored.split(DELIMITER)
    }

    fun add(context: Context, query: String) {
        if (query.isBlank()) return
        val history = get(context).toMutableList()
        history.remove(query)
        history.add(0, query)
        while (history.size > MAX_SIZE) history.removeAt(history.size - 1)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HISTORY, history.joinToString(DELIMITER))
            .apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_HISTORY)
            .apply()
    }
}

/**
 * 检查当前应用是否被选为系统的「模拟位置信息应用」。
 * 通过尝试 addTestProvider 来判断——如果未选中会抛 SecurityException。
 * 检测后立即 removeTestProvider 清理，避免污染后续 Service 启动。
 */
private fun isMockLocationApp(context: Context): Boolean {
    val lm = context.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
    val provider = android.location.LocationManager.GPS_PROVIDER
    return try {
        lm.addTestProvider(
            provider,
            false, false, false, false,
            true, true, true,
            android.location.Criteria.POWER_LOW,
            android.location.Criteria.ACCURACY_FINE
        )
        // 检测成功，立即清理，不留残留状态
        try { lm.removeTestProvider(provider) } catch (_: Exception) {}
        true
    } catch (e: SecurityException) {
        false
    } catch (e: Exception) {
        // IllegalStateException / IllegalArgumentException 表示已是 test provider，说明有权限
        try { lm.removeTestProvider(provider) } catch (_: Exception) {}
        true
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val mapView = remember { MapView(context) }
    var aMap by remember { mutableStateOf<AMap?>(null) }
    var targetLocation by remember { mutableStateOf<LatLng?>(null) }
    var targetMarker by remember { mutableStateOf<Marker?>(null) }
    var isStarted by rememberSaveable { mutableStateOf(false) }
    var searchText by rememberSaveable { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<PoiItem>>(emptyList()) }
    var showDropdown by remember { mutableStateOf(false) }
    var isSearchFocused by remember { mutableStateOf(false) }
    var searchHistory by remember { mutableStateOf(SearchHistory.get(context)) }
    var showMockAppDialog by remember { mutableStateOf(false) }
    // 搜索请求 token：每次发起搜索递增，回调里比对以忽略过期结果，
    // 避免用户清空输入后旧结果覆盖历史记录的显示。
    var searchToken by remember { mutableStateOf(0) }

    // 观察 Service 注入状态：INJECTING 时显示 loading，FAILED 时提示并回滚
    val mockStatus by MockState.status.collectAsState()
    val isLoading = mockStatus == MockStatus.INJECTING

    // 注入失败时回滚 isStarted 并提示
    LaunchedEffect(mockStatus) {
        if (mockStatus == MockStatus.FAILED) {
            isStarted = false
            showMockAppDialog = true
        }
    }

    // 搜索 POI
    val searchPoi = { query: String ->
        if (query.isNotEmpty()) {
            val currentToken = ++searchToken
            val poiQuery = PoiSearch.Query(query, "", "")
            poiQuery.pageSize = 10
            val poiSearch = PoiSearch(context, poiQuery)
            poiSearch.setOnPoiSearchListener(object : PoiSearch.OnPoiSearchListener {
                override fun onPoiSearched(result: PoiResult?, errorCode: Int) {
                    // PoiSearch 回调在后台线程，切到主线程更新 Compose 状态
                    Handler(Looper.getMainLooper()).post {
                        // 忽略过期结果：用户可能已清空输入，旧结果不应覆盖历史记录
                        if (currentToken != searchToken) return@post
                        if (errorCode == 1000 && result != null) {
                            searchResults = result.pois ?: emptyList()
                            showDropdown = searchResults.isNotEmpty()
                        } else {
                            searchResults = emptyList()
                            showDropdown = false
                        }
                    }
                }
                override fun onPoiItemSearched(poiItem: PoiItem?, errorCode: Int) {}
            })
            poiSearch.searchPOIAsyn()
        } else {
            // 清空输入：使进行中的搜索失效，清空结果，显示历史记录
            searchToken++
            searchResults = emptyList()
            showDropdown = false
        }
    }

    val selectPoiItem = { poi: PoiItem ->
        val latLng = LatLng(poi.latLonPoint.latitude, poi.latLonPoint.longitude)
        targetLocation = latLng
        aMap?.animateCamera(CameraUpdateFactory.newLatLngZoom(latLng, 17f))
        targetMarker?.remove()
        targetMarker = aMap?.addMarker(
            MarkerOptions()
                .position(latLng)
                .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_RED))
        )
        // 保存搜索记录
        SearchHistory.add(context, searchText)
        searchHistory = SearchHistory.get(context)
        searchText = poi.title
        showDropdown = false
    }

    // 地图生命周期
    DisposableEffect(mapView) {
        mapView.onCreate(null)
        onDispose {
            mapView.onDestroy()
        }
    }

    // 定位样式：LOCATION_TYPE_LOCATION_ROTATE 显示带方向箭头的蓝点，会跟随设备转向旋转
    val myLocationStyle = remember {
        MyLocationStyle().apply {
            myLocationType(MyLocationStyle.LOCATION_TYPE_LOCATION_ROTATE)
            interval(2000)
        }
    }

    // 监听生命周期，权限授予后回到页面时重新激活定位（仅在未模拟时）
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && !isStarted) {
                aMap?.let { map ->
                    val granted = ContextCompat.checkSelfPermission(
                        context, Manifest.permission.ACCESS_FINE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED
                    if (granted) {
                        map.myLocationStyle = myLocationStyle
                        map.isMyLocationEnabled = true
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 启动 mock 时保持原生"我的位置"蓝点图层开启（带方向箭头，跟随设备转向），
    // 让高德 SDK 接收 mock 位置并显示蓝点在目标位置；停止 mock 时恢复默认定位。
    LaunchedEffect(isStarted) {
        aMap?.let { map ->
            if (isStarted) {
                targetLocation?.let { loc ->
                    // 移动相机到模拟目标位置
                    map.animateCamera(CameraUpdateFactory.newLatLngZoom(loc, 17f))
                    // 移除红色目标 marker，避免与原生蓝点重叠
                    targetMarker?.remove()
                    targetMarker = null
                }
            } else {
                // 停止 mock：恢复高德自带自动定位
                val granted = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    map.myLocationStyle = myLocationStyle
                    map.isMyLocationEnabled = true
                }
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(
            factory = {
                mapView.apply {
                    getMap().let { map ->
                        aMap = map
                        // 设置定位样式并激活
                        map.myLocationStyle = myLocationStyle
                        val granted = ContextCompat.checkSelfPermission(
                            context, Manifest.permission.ACCESS_FINE_LOCATION
                        ) == PackageManager.PERMISSION_GRANTED
                        map.isMyLocationEnabled = granted
                        map.uiSettings.isZoomControlsEnabled = true
                        map.setOnMapClickListener { latLng ->
                            targetLocation = latLng
                            targetMarker?.remove()
                            targetMarker = map.addMarker(
                                MarkerOptions()
                                    .position(latLng)
                                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_RED))
                            )
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // 搜索栏 + 下拉列表
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .statusBarsPadding()
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = Color.White.copy(alpha = 0.95f),
                shadowElevation = 4.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextField(
                        value = searchText,
                        onValueChange = {
                            searchText = it
                            searchPoi(it)
                        },
                        placeholder = { Text("搜索地点...") },
                        modifier = Modifier
                            .weight(1f)
                            .onFocusChanged { isSearchFocused = it.isFocused },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent
                        ),
                        singleLine = true
                    )
                    IconButton(onClick = {
                        searchPoi(searchText)
                        if (searchText.isNotBlank()) {
                            SearchHistory.add(context, searchText)
                            searchHistory = SearchHistory.get(context)
                        }
                    }) {
                        Icon(Icons.Default.Search, contentDescription = "搜索")
                    }
                }
            }

            // 下拉区域：搜索结果 或 搜索历史
            // 只要搜索框为空且有历史记录就显示历史；有搜索结果时优先显示结果
            val showResults = showDropdown && searchResults.isNotEmpty()
            val showHistory = !showResults && searchText.isEmpty() && searchHistory.isNotEmpty()

            if (showResults || showHistory) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    shape = MaterialTheme.shapes.medium,
                    color = Color.White,
                    shadowElevation = 8.dp
                ) {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 300.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        if (showResults) {
                            // 搜索结果列表
                            searchResults.forEachIndexed { index, poi ->
                                Text(
                                    text = poi.title,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { selectPoiItem(poi) }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                if (index < searchResults.lastIndex) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                        color = Color.LightGray.copy(alpha = 0.5f)
                                    )
                                }
                            }
                        } else {
                            // 搜索历史列表
                            searchHistory.forEachIndexed { index, query ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            searchText = query
                                            searchPoi(query)
                                        }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Default.History,
                                        contentDescription = null,
                                        tint = Color.Gray,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Text(
                                        text = query,
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                                if (index < searchHistory.lastIndex) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                        color = Color.LightGray.copy(alpha = 0.5f)
                                    )
                                }
                            }
                            // 清除历史
                            Text(
                                text = "清除搜索历史",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        SearchHistory.clear(context)
                                        searchHistory = emptyList()
                                    }
                                    .padding(12.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.Gray,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }

        // 启动/停止按钮
        FloatingActionButton(
            onClick = {
                if (isStarted) {
                    val intent = Intent(context, MockLocationService::class.java).apply {
                        action = "STOP"
                    }
                    context.startService(intent)
                    isStarted = false
                    // marker 移除由 LaunchedEffect(isStarted) 处理
                } else {
                    targetLocation?.let { loc ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                            !Settings.canDrawOverlays(context)
                        ) {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                            context.startActivity(intent)
                            return@FloatingActionButton
                        }

                        // 检查是否被选为系统的「模拟位置信息应用」
                        if (!isMockLocationApp(context)) {
                            showMockAppDialog = true
                            return@FloatingActionButton
                        }

                        val intent = Intent(context, MockLocationService::class.java).apply {
                            putExtra("lat", loc.latitude)
                            putExtra("lng", loc.longitude)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            context.startForegroundService(intent)
                        } else {
                            context.startService(intent)
                        }
                        isStarted = true
                        // 相机移动和 marker 添加由 LaunchedEffect(isStarted) 处理
                    }
                }
            },
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(16.dp),
            containerColor = if (isStarted) Color(0xFFF44336) else Color(0xFF4CAF50)
        ) {
            Icon(
                if (isStarted) Icons.Default.Stop else Icons.Default.PlayArrow,
                contentDescription = if (isStarted) "停止" else "启动",
                tint = Color.White
            )
        }

        // 未选择模拟位置应用时提示
        if (showMockAppDialog) {
            AlertDialog(
                onDismissRequest = { showMockAppDialog = false },
                title = { Text("需要设置模拟位置应用") },
                text = {
                    Text(
                        "虚拟定位功能需要先将本应用设为系统的「模拟位置信息应用」。\n\n" +
                        "请前往：开发者选项 → 选择模拟位置信息应用 → 选择「虚拟打卡」。\n\n" +
                        "设置完成后返回重试即可。"
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        showMockAppDialog = false
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }) { Text("去设置") }
                },
                dismissButton = {
                    TextButton(onClick = { showMockAppDialog = false }) { Text("取消") }
                }
            )
        }

        // 注入中 loading 覆盖层
        if (isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.4f)),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = Color.White,
                    shadowElevation = 8.dp
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(16.dp))
                        Text(
                            text = "正在设置虚拟定位...",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        }
    }
}
