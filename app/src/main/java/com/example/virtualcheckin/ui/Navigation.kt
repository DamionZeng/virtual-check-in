package com.example.virtualcheckin.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Settings as SettingsIcon
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Settings as SettingsOutlined
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.example.virtualcheckin.ui.map.MapScreen
import com.example.virtualcheckin.ui.settings.SettingsScreen

@Composable
fun MainNavigation() {
    var currentTab by remember { mutableIntStateOf(0) }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f)) {
            // MapScreen 始终保持在组合中，永不销毁。
            // 这样切换到设置页时 MapView 不会被 onDestroy，
            // 避免高德地图 GL 引擎在渲染过程中被 nativeDestroy 引发的 SIGABRT 崩溃。
            MapScreen(modifier = Modifier.fillMaxSize())

            // SettingsScreen 作为覆盖层显示在地图上方。
            // 显示时自然拦截所有触摸事件；移除时只是移除 Compose UI，
            // 不涉及原生资源销毁，安全无副作用。
            if (currentTab == 1) {
                SettingsScreen(modifier = Modifier.fillMaxSize())
            }
        }

        NavigationBar {
            NavigationBarItem(
                selected = currentTab == 0,
                onClick = { currentTab = 0 },
                icon = {
                    Icon(
                        if (currentTab == 0) Icons.Filled.LocationOn else Icons.Outlined.LocationOn,
                        contentDescription = "定位"
                    )
                },
                label = { Text("定位") }
            )
            NavigationBarItem(
                selected = currentTab == 1,
                onClick = { currentTab = 1 },
                icon = {
                    Icon(
                        if (currentTab == 1) Icons.Filled.SettingsIcon else Icons.Outlined.SettingsOutlined,
                        contentDescription = "设置"
                    )
                },
                label = { Text("设置") }
            )
        }
    }
}
