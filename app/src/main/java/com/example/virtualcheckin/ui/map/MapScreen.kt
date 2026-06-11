package com.example.virtualcheckin.ui.map

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapView
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.Marker
import com.amap.api.maps.model.MarkerOptions
import com.amap.api.services.core.PoiItem
import com.amap.api.services.poisearch.PoiResult
import com.amap.api.services.poisearch.PoiSearch
import com.example.virtualcheckin.service.MockLocationService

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
    var mockMarker by remember { mutableStateOf<Marker?>(null) }
    var isStarted by remember { mutableStateOf(false) }
    var searchText by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<PoiItem>>(emptyList()) }
    var showDropdown by remember { mutableStateOf(false) }

    // Search logic
    val searchPoi = { query: String ->
        if (query.isNotEmpty()) {
            val poiQuery = PoiSearch.Query(query, "", "")
            poiQuery.pageSize = 10
            val poiSearch = PoiSearch(context, poiQuery)
            poiSearch.setOnPoiSearchListener(object : PoiSearch.OnPoiSearchListener {
                override fun onPoiSearched(result: PoiResult?, errorCode: Int) {
                    if (errorCode == 1000 && result != null) {
                        searchResults = result.pois ?: emptyList()
                        showDropdown = searchResults.isNotEmpty()
                    }
                }
                override fun onPoiItemSearched(poiItem: PoiItem?, errorCode: Int) {}
            })
            poiSearch.searchPOIAsyn()
        } else {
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
        searchText = poi.title
        showDropdown = false
    }

    DisposableEffect(mapView) {
        mapView.onCreate(null)
        onDispose {
            mapView.onDestroy()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(
            factory = {
                mapView.apply {
                    getMap().let { map ->
                        aMap = map
                        map.isMyLocationEnabled = true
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

        // Search Bar + Dropdown
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .statusBarsPadding()
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = Color.White.copy(alpha = 0.9f),
                shadowElevation = 4.dp
            ) {
                Row(
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextField(
                        value = searchText,
                        onValueChange = {
                            searchText = it
                            searchPoi(it)
                        },
                        placeholder = { Text("搜索地点...") },
                        modifier = Modifier.weight(1f),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent
                        ),
                        singleLine = true
                    )
                    IconButton(onClick = { searchPoi(searchText) }) {
                        Icon(Icons.Default.Search, contentDescription = "Search")
                    }
                }
            }

            // Search Results Dropdown
            if (showDropdown && searchResults.isNotEmpty()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    shape = MaterialTheme.shapes.medium,
                    color = Color.White,
                    shadowElevation = 8.dp
                ) {
                    Column {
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
                    }
                }
            }
        }

        // Start/Stop Button
        FloatingActionButton(
            onClick = {
                if (isStarted) {
                    val intent = Intent(context, MockLocationService::class.java).apply {
                        action = "STOP"
                    }
                    context.startService(intent)
                    isStarted = false
                    mockMarker?.remove()
                    mockMarker = null
                } else {
                    targetLocation?.let { loc ->
                        // Check SYSTEM_ALERT_WINDOW permission (required for floating overlay)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                            !Settings.canDrawOverlays(context)
                        ) {
                            // Launch system settings to request overlay permission
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                            context.startActivity(intent)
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
                        // Show mock location marker on map
                        aMap?.animateCamera(CameraUpdateFactory.newLatLngZoom(loc, 17f))
                        mockMarker?.remove()
                        mockMarker = aMap?.addMarker(
                            MarkerOptions()
                                .position(loc)
                                .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_BLUE))
                                .title("模拟定位位置")
                                .snippet("lat: ${String.format("%.6f", loc.latitude)}, lng: ${String.format("%.6f", loc.longitude)}")
                        )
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
                contentDescription = if (isStarted) "Stop" else "Start",
                tint = Color.White
            )
        }
    }
}
