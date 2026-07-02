# VirtualCheckIn — Code Wiki

> 本文档基于仓库实际代码生成，描述当前代码库的真实结构与实现。
> 仓库根目录另有 `PRD-VirtualCheckIn-AI-Studio.md`，描述的是 2.0 版本的未来愿景（Gemini AI + Firebase + Google Maps），与本 Wiki 记录的当前实现有所差异，请勿混淆。

---

## 目录

1. [项目概述](#1-项目概述)
2. [项目整体架构](#2-项目整体架构)
3. [目录结构](#3-目录结构)
4. [主要模块职责](#4-主要模块职责)
5. [关键类与函数说明](#5-关键类与函数说明)
6. [依赖关系](#6-依赖关系)
7. [项目运行方式](#7-项目运行方式)
8. [测试体系](#8-测试体系)
9. [已知局限与改进方向](#9-已知局限与改进方向)

---

## 1. 项目概述

### 1.1 项目定位

**VirtualCheckIn** 是一款 Android 虚拟定位签到工具，允许用户在地图上选取目标地点（或通过关键词搜索 POI），启动前台服务向系统注入模拟位置数据，从而实现"虚拟签到"。

### 1.2 核心能力（当前实现）

| 能力 | 说明 |
|------|------|
| 地图展示与交互 | 基于高德地图 SDK（AMap）渲染地图、点击选点、POI 搜索 |
| 模拟定位注入 | 前台 Service 同时向 GPS / Network / Passive 三个 Provider 注入位置 |
| 自然轨迹生成 | 基于 Ornstein-Uhlenbeck 随机过程，生成方向、速度平滑变化的拟真轨迹 |
| 坐标系转换 | GCJ-02（高德/火星坐标）↔ WGS-84（GPS 原始坐标）双向转换 |
| 反检测屏蔽 | 反射隐藏 `isFromMockProvider` 标志；ContentProvider 拦截 `mock_location` 设置查询 |
| 悬浮指示器 | 模拟开启时显示可拖拽的悬浮窗图标 |
| 本地数据存储 | Room 数据库存储签到记录（基础实现） |

### 1.3 技术栈概览

| 维度 | 选型 |
|------|------|
| 语言 | Kotlin 2.3.21 |
| 构建 | Gradle 9.5.1 (KTS) + Version Catalog |
| UI | Jetpack Compose + Material 3 (Compose BOM 2026.05.01) |
| 依赖注入 | Hilt 2.59.2 |
| 导航 | Navigation 3 (androidx.navigation3 1.1.2) |
| 本地存储 | Room 2.8.4 |
| 地图 | 高德地图 3D SDK 9.5.0 + 搜索 SDK 9.4.5 |
| 异步 | Kotlin Coroutines + Flow |
| 测试 | JUnit4 + kotlinx-coroutines-test + Hilt Testing + Compose Test |
| 编译工具 | KSP 2.3.9 |
| 最低 SDK | 23 (Android 6.0) |
| 目标 SDK | 36 (Android 16) |

---

## 2. 项目整体架构

### 2.1 架构分层

项目采用 **单向依赖的分层架构**（UI → Domain/Data → Local），符合 Android 推荐的"UI layer → Data layer"模式：

```
┌─────────────────────────────────────────────────────────┐
│                      UI Layer                            │
│   Compose Screen  →  ViewModel (StateFlow/UiState)       │
│   MainActivity / MapScreen / CheckInScreen / Navigation  │
└──────────────────────────┬──────────────────────────────┘
                           │ 依赖注入 (Hilt)
┌──────────────────────────┴──────────────────────────────┐
│                    Data Layer                            │
│   CheckInRepository (接口) / DefaultCheckInRepository    │
│   Room: AppDatabase / CheckInDao / CheckIn(Entity)       │
└──────────────────────────┬──────────────────────────────┘
                           │
┌──────────────────────────┴──────────────────────────────┐
│              Service / Util Layer                        │
│   MockLocationService (前台服务，核心引擎)                │
│   CoordinateConverter (坐标系转换工具)                    │
└─────────────────────────────────────────────────────────┘
```

### 2.2 架构特点

- **Hilt 全局依赖注入**：`@HiltAndroidApp` 在 `VirtualCheckIn` 中启用，`MainActivity` 用 `@AndroidEntryPoint`，ViewModel 用 `@HiltViewModel`。
- **单向数据流**：Repository 暴露 `Flow<List<String>>`，ViewModel 转换为 `StateFlow<UiState>`，Compose 订阅渲染。
- **离线优先**：Room 数据库作为本地唯一数据源（PRD 中规划的 Firestore 云同步尚未实现）。
- **前台服务常驻**：模拟定位通过 `foregroundServiceType="location"` 的 Service 持续注入，保证后台不被杀。

### 2.3 当前实现的简化导航流

```
MainActivity
  └── MainNavigation (Navigation 3)
       └── MapScreen  ← 当前唯一的入口页面
```

> 注：`CheckInScreen` 及其 ViewModel 已实现但**未接入导航**，当前导航仅注册了 `Main` → `MapScreen` 一条路由。

---

## 3. 目录结构

```
architecture-templates/
├── app/
│   ├── build.gradle.kts              # 应用模块构建脚本
│   ├── proguard-rules.pro            # 混淆规则（含 AMap keep 规则）
│   ├── schemas/                      # Room 数据库 schema 导出（v1）
│   │   └── .../AppDatabase/1.json
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml   # 清单（权限、Service、Provider 注册）
│       │   ├── java/com/example/virtualcheckin/
│       │   │   ├── VirtualCheckIn.kt          # Application 入口（@HiltAndroidApp）
│       │   │   ├── data/
│       │   │   │   ├── CheckInRepository.kt   # Repository 接口 + 默认实现
│       │   │   │   ├── di/
│       │   │   │   │   └── DataModule.kt      # Repository 绑定 + Fake 实现
│       │   │   │   └── local/
│       │   │   │       ├── database/
│       │   │   │       │   ├── AppDatabase.kt # Room 数据库
│       │   │   │       │   └── CheckIn.kt     # Entity + DAO
│       │   │   │       └── di/
│       │   │   │           └── DatabaseModule.kt  # 数据库 Provider
│       │   │   ├── service/
│       │   │   │   └── MockLocationService.kt # 核心模拟定位服务
│       │   │   ├── ui/
│       │   │   │   ├── MainActivity.kt        # 入口 Activity
│       │   │   │   ├── Navigation.kt          # Navigation 3 主导航
│       │   │   │   ├── NavigationKeys.kt      # 导航键定义
│       │   │   │   ├── checkin/
│       │   │   │   │   ├── CheckInScreen.kt   # 签到列表 UI（未接入导航）
│       │   │   │   │   └── CheckInViewModel.kt
│       │   │   │   ├── map/
│       │   │   │   │   └── MapScreen.kt       # 地图主界面
│       │   │   │   └── theme/
│       │   │   │       ├── Color.kt           # 颜色定义
│       │   │   │       ├── Theme.kt           # Material 主题
│       │   │   │       └── Type.kt            # 字体排版
│       │   │   └── util/
│       │   │       └── CoordinateConverter.kt # 坐标系转换
│       │   └── res/                           # 资源（图标、字符串、主题）
│       ├── test/                              # 单元测试
│       └── androidTest/                       # 仪器测试
├── gradle/
│   ├── libs.versions.toml            # Version Catalog 依赖版本
│   └── wrapper/                      # Gradle Wrapper
├── build.gradle.kts                  # 根构建脚本（空壳）
├── settings.gradle.kts               # 项目设置（rootProject.name = "VirtualCheckIn"）
├── gradle.properties                 # Gradle 配置
├── gradlew / gradlew.bat             # Gradle Wrapper 脚本
└── PRD-VirtualCheckIn-AI-Studio.md   # 2.0 版本产品需求文档（未来愿景）
```

---

## 4. 主要模块职责

### 4.1 `service` — 模拟定位引擎（核心模块）

| 组件 | 职责 |
|------|------|
| `MockLocationService` | 前台 Service，负责整个模拟定位生命周期：启用 TestProvider、注入位置、生成自然轨迹、管理悬浮窗、隐藏 mock 标志 |
| `MockDetectionShieldProvider` | 内嵌 ContentProvider，拦截对 `Settings.Secure("mock_location")` 的查询，返回空结果以规避检测 |

**启动流程**：`MapScreen` → `startForegroundService(intent)` 携带 lat/lng → `onStartCommand` → `startMocking()` → 坐标转换 → 启用三 Provider → 注入初始位置 → 定时任务循环注入。

### 4.2 `ui` — 表现层

| 组件 | 职责 |
|------|------|
| `MainActivity` | 入口 Activity，申请定位权限、启用 edge-to-edge、装载 Compose 内容 |
| `MainNavigation` | 使用 Navigation 3 搭建导航，当前仅 `Main` → `MapScreen` |
| `MapScreen` | 地图主界面：AMap 渲染、POI 搜索、点击选点、启停模拟按钮 |
| `CheckInScreen` / `CheckInViewModel` | 签到记录的列表展示与新增（模板功能，未接入导航） |
| `theme/` | Material 3 主题、配色、字体 |

### 4.3 `data` — 数据层

| 组件 | 职责 |
|------|------|
| `CheckInRepository` | 签到数据仓库接口，暴露 `Flow<List<String>>` 与 `add()` |
| `DefaultCheckInRepository` | 默认实现，委托 `CheckInDao` 操作 Room |
| `AppDatabase` | Room 数据库定义，version=1，含 `CheckIn` 实体 |
| `CheckIn` (Entity) | 签到实体（仅 `name` 字段 + 自增 `uid` 主键） |
| `CheckInDao` | DAO，查询最近 10 条 + 插入 |
| `DatabaseModule` | Hilt 模块，提供 `AppDatabase` 与 `CheckInDao` 单例 |
| `DataModule` | Hilt 模块，绑定 `CheckInRepository` 接口到默认实现；含 `FakeCheckInRepository` |

### 4.4 `util` — 工具层

| 组件 | 职责 |
|------|------|
| `CoordinateConverter` | GCJ-02 ↔ WGS-84 双向转换，高德坐标与 Android LocationManager 坐标互转 |

### 4.5 `di` — 依赖注入

通过两个 Hilt 模块完成：
- `DatabaseModule`（`@Provides`）：`AppDatabase` + `CheckInDao`
- `DataModule`（`@Binds`）：`CheckInRepository` 接口绑定

---

## 5. 关键类与函数说明

### 5.1 `MockLocationService`（核心）

文件：[MockLocationService.kt](app/src/main/java/com/example/virtualcheckin/service/MockLocationService.kt)

前台 Service，整个模拟定位的核心。承担位置注入、轨迹生成、悬浮窗、反检测四类职责。

#### 关键函数

| 函数 | 作用 |
|------|------|
| `onStartCommand(intent, flags, startId)` | 入口：读取 `lat`/`lng` extra 或 `STOP` action，分发到 `startMocking` / `stopMocking` |
| `startMocking(lat, lng)` | 启动模拟：坐标 GCJ→WGS 转换 → 初始化三 Provider 位置（GPS/Network/Passive 各带不同偏移）→ 启用 Provider → 注册被动监听 → 显示悬浮窗 → 注入初始位置 → 启动主线程与后台线程的定时注入任务 |
| `advanceTrajectory()` | **轨迹核心**：Ornstein-Uhlenbeck 随机过程推进一步——方向慢漂移、速度均值回归（0.1–1.5 m/s）、位置漂移超 5m 时弹簧式回拉、Network 跟随 GPS 带独立偏移、方位角线性插值平滑、高度慢漂移 |
| `injectLocation(provider, lat, lng)` | 构造 `Location` 并按 Provider 特征填充：GPS（精度 3–8m，含卫星数/HDOP/VDOP/海拔/方位/速度）、Network（精度 15–50m，无海拔方位）、Passive（镜像 GPS）。再反射调用 `setIsFromMockProvider(false)` 隐藏 mock 标志，最后 `setTestProviderLocation` 注入 |
| `enableProvider(provider)` | 启用 TestProvider，若不存在则 `addTestProvider` 创建（POWER_LOW + ACCURACY_FINE） |
| `registerGnssCallback()` | 注册 GNSS 状态回调，在卫星状态变化/首次定位时触发额外注入，增强真实性 |
| `showFloatingOverlay()` | 通过 `WindowManager` 添加 `TYPE_APPLICATION_OVERLAY` 悬浮窗（锁图标），支持拖拽 |
| `stopMocking()` | 停止：移除回调、注销监听、隐藏悬浮窗、禁用并清理 Provider、触发一次真实 GPS 更新 |
| `createNotification()` | 创建低优先级前台通知（Android O+ 含 Channel） |
| `lerpAngle(from, to, t)` | 角度线性插值，处理 360° 环绕 |
| `haversineMeters(...)` | Haversine 公式估算两点米距 |

#### 关键状态字段

| 字段 | 含义 |
|------|------|
| `gpsLat/gpsLng`, `netLat/netLng`, `passiveLat/passiveLng` | 三 Provider 各自的当前 WGS-84 位置 |
| `walkDirection` | 当前行走方向（弧度），慢漂移 |
| `walkSpeed` | 当前速度（m/s），0.1–1.5 |
| `baseLatitude/baseLongitude` | 目标基准坐标，轨迹围绕此点均值回归 |
| `mockIntervalMs` (500ms) / `bgMockIntervalMs` (200ms) | 主线程/后台线程注入间隔，含 ±随机抖动 |
| `setIsFromMockProviderMethod` | 反射缓存的方法，用于隐藏 mock 标志 |

#### 内嵌 `MockDetectionShieldProvider`

| 函数 | 作用 |
|------|------|
| `query(...)` | 拦截 `settings/secure` 路径下针对 `mock_location` 的查询，返回空 `MatrixCursor`；非相关查询返回 `null` 放行 |

> ⚠️ 清单注释指出：Android 强制只有系统 SettingsProvider 才能持有 `settings` authority，此屏蔽在多数设备上效果有限，属"尽力而为"。

### 5.2 `CoordinateConverter`（工具）

文件：[CoordinateConverter.kt](app/src/main/java/com/example/virtualcheckin/util/CoordinateConverter.kt)

| 函数 | 作用 |
|------|------|
| `gcj02ToWgs84(lat, lng)` | 火星坐标 → WGS-84，`MockLocationService` 启动时用此把地图选点转成注入坐标 |
| `wgs84ToGcj02(lat, lng)` | WGS-84 → 火星坐标（反向） |
| `transformLat / transformLng` | 内部偏移多项式计算 |

基于标准 GCJ-02 算法（长半轴 `a=6378245`，扁率 `ee=0.00669342`）。

### 5.3 `MapScreen`（主界面）

文件：[MapScreen.kt](app/src/main/java/com/example/virtualcheckin/ui/map/MapScreen.kt)

| 关键逻辑 | 说明 |
|---------|------|
| `searchPoi(query)` | 使用高德 `PoiSearch` 异步搜索 POI，结果填入下拉列表 |
| `selectPoiItem(poi)` | 选中 POI → 设为目标点 → 相机移动 → 添加红色标记 |
| 地图点击监听 | 点击地图任意点设为目标，添加红色标记 |
| `FloatingActionButton` | 启停按钮：启动时校验 `SYSTEM_ALERT_WINDOW` 权限（缺则跳转设置），构造 Intent 携带 lat/lng 启动 `MockLocationService`；停止时发送 `STOP` action |
| `DisposableEffect` | 管理 `MapView` 生命周期（`onCreate`/`onDestroy`） |

### 5.4 数据层关键类

#### `CheckInRepository` / `DefaultCheckInRepository`

文件：[CheckInRepository.kt](app/src/main/java/com/example/virtualcheckin/data/CheckInRepository.kt)

```kotlin
interface CheckInRepository {
    val checkIns: Flow<List<String>>
    suspend fun add(name: String)
}
```

默认实现把 `CheckIn` 实体映射为纯字符串列表暴露给 UI。

#### `AppDatabase` / `CheckIn` / `CheckInDao`

文件：[CheckIn.kt](app/src/main/java/com/example/virtualcheckin/data/local/database/CheckIn.kt)

- `CheckIn` 实体：仅 `name: String` + 自增 `uid`
- `CheckInDao.getCheckIns()`：`SELECT * FROM checkin ORDER BY uid DESC LIMIT 10`，返回 `Flow`
- `CheckInDao.insertCheckIn(item)`：suspend 插入

#### `DatabaseModule` / `DataModule`

| 模块 | 提供内容 |
|------|---------|
| `DatabaseModule` | `@Singleton AppDatabase`（数据库名 `"CheckIn"`）、`CheckInDao` |
| `DataModule` | `@Binds DefaultCheckInRepository → CheckInRepository`；附带 `FakeCheckInRepository`（返回固定 `["One","Two","Three"]`，`add` 抛 `NotImplementedError`） |

### 5.5 `CheckInViewModel`

文件：[CheckInViewModel.kt](app/src/main/java/com/example/virtualcheckin/ui/checkin/CheckInViewModel.kt)

- `uiState: StateFlow<CheckInUiState>`：Repository Flow → `Success`，异常 → `Error`，初始 `Loading`，`WhileSubscribed(5000)`
- `addCheckIn(name)`：协程内调用 `repository.add()`
- `CheckInUiState`：sealed interface（`Loading` / `Error(throwable)` / `Success(data)`）

### 5.6 `VirtualCheckIn`（Application）

文件：[VirtualCheckIn.kt](app/src/main/java/com/example/virtualcheckin/VirtualCheckIn.kt)

`@HiltAndroidApp`，`onCreate` 中调用 `MapsInitializer.updatePrivacyShow/updatePrivacyAgree` 完成高德 SDK 隐私合规初始化。

### 5.7 `MainActivity`

文件：[MainActivity.kt](app/src/main/java/com/example/virtualcheckin/ui/MainActivity.kt)

`@AndroidEntryPoint`，`onCreate` 中：注册定位权限请求 Launcher、检查并申请 `ACCESS_FINE/COARSE_LOCATION`、`enableEdgeToEdge`、`setContent` 装载 `MyApplicationTheme` → `MainNavigation`。

---

## 6. 依赖关系

### 6.1 模块内依赖图

```
MapScreen
   ├── AMap SDK (maps + services/poisearch)
   ├── MockLocationService (启动/停止)
   └── Android Compose UI

MockLocationService
   ├── CoordinateConverter (GCJ→WGS)
   ├── LocationManager (系统服务)
   └── WindowManager (悬浮窗)

CheckInViewModel → CheckInRepository → CheckInDao → AppDatabase (Room)
                                                           ↑
                                                  DatabaseModule (Hilt 提供)
CheckInScreen → CheckInViewModel (hiltViewModel)
MainNavigation → MapScreen (当前唯一路由)
MainActivity → MainNavigation → MyApplicationTheme
```

### 6.2 第三方依赖（来自 `libs.versions.toml`）

| 类别 | 依赖 | 版本 |
|------|------|------|
| AndroidX Core | `androidx.core:core-ktx` | 1.18.0 |
| Activity | `androidx.activity:activity-compose` | 1.13.0 |
| Lifecycle | `lifecycle-runtime-ktx` / `runtime-compose` / `viewmodel-compose` / `viewmodel-navigation3` | 2.10.0 |
| Compose | Compose BOM 2026.05.01（ui, material3, material-icons-extended, tooling, test） | BOM 统一 |
| Hilt | `hilt-android` + `hilt-compiler` + `hilt-android-testing` | 2.59.2 |
| Hilt 扩展 | `androidx.hilt:hilt-lifecycle-viewmodel-compose` | 1.3.0 |
| Room | `room-runtime` + `room-ktx` + `room-compiler`(KSP) | 2.8.4 |
| Navigation | `navigation3-runtime` + `navigation3-ui` | 1.1.2 |
| 高德地图 | `com.amap.api:3dmap` | 9.5.0 |
| 高德定位 | `com.amap.api:location` | 6.1.0 |
| 高德搜索 | `com.amap.api:search` | 9.4.5 |
| 测试 | `junit:4.13.2`, `kotlinx-coroutines-test:1.11.0`, `androidx.test:*`, Compose test | — |
| 构建插件 | AGP 9.2.1, Kotlin 2.3.21, KSP 2.3.9, compose-compiler, kotlin-serialization | — |

> 注：Version Catalog 中还声明了 `baidu-maps-sdk` / `baidu-maps-search` 与 `amap-location`，但 `app/build.gradle.kts` 实际只引入了 `amap-maps` 与 `amap-search`。

### 6.3 Gradle 插件

```kotlin
plugins {
    alias(libs.plugins.android.application)   // AGP
    alias(libs.plugins.hilt.gradle)           // Hilt
    alias(libs.plugins.ksp)                   // KSP (Room/Hilt 注解处理)
    alias(libs.plugins.compose.compiler)      // Compose 编译器
    alias(libs.plugins.kotlin.serialization)  // kotlinx.serialization
}
```

### 6.4 Android 权限依赖

| 权限 | 用途 |
|------|------|
| `INTERNET` / `ACCESS_NETWORK_STATE` / `ACCESS_WIFI_STATE` | 地图与 POI 搜索网络 |
| `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` | 定位 |
| `ACCESS_MOCK_LOCATION` | TestProvider 注入 |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_LOCATION` | 模拟定位前台服务 |
| `SYSTEM_ALERT_WINDOW` | 悬浮窗指示器（运行时申请） |

---

## 7. 项目运行方式

### 7.1 环境要求

- **JDK**：17+（Gradle 9.5.1 要求）
- **Android SDK**：compileSdk 36 / targetSdk 36，需安装 Android 16 (API 36) 平台
- **Android Studio**：建议最新版（兼容 AGP 9.2.1）
- **Gradle**：9.5.1（已通过 Wrapper 提供，无需手动安装）

### 7.2 配置高德 API Key

项目通过 `local.properties`（gitignore，不入库）读取高德 Key 与签名信息：

```properties
# local.properties（需自行创建，勿提交）
AMAP_KEY=你的高德地图Key
KEYSTORE_PATH=签名keystore的相对/绝对路径
KEYSTORE_PASSWORD=keystore密码
KEY_ALIAS=key别名
KEY_PASSWORD=key密码
```

`AMAP_KEY` 会通过 `manifestPlaceholders["AMAP_KEY"]` 注入 `AndroidManifest.xml` 的：

```xml
<meta-data android:name="com.amap.api.v2.apikey" android:value="${AMAP_KEY}" />
```

> 高德 Key 需在高德开放平台申请，并绑定应用包名 `com.example.virtualcheckin` 与签名 SHA1。

### 7.3 构建命令

```bash
# Windows
./gradlew.bat assembleDebug          # 构建 Debug APK
./gradlew.bat installDebug           # 构建并安装到已连接设备
./gradlew.bat assembleRelease        # 构建 Release（需配置签名）

# 单元测试
./gradlew.bat test

# 仪器测试（需连接设备/模拟器）
./gradlew.bat connectedAndroidTest
```

Release 构建会启用 `isMinifyEnabled` + `isShrinkResources`，按 `proguard-rules.pro` 混淆（含 AMap keep 规则）。

### 7.4 运行前置条件（设备侧）

1. **开启开发者选项** → 启用"允许模拟位置"（或在 App 内被引导设置 TestProvider）
2. **授予定位权限**：首次启动 `MainActivity` 会请求 `ACCESS_FINE/COARSE_LOCATION`
3. **授予悬浮窗权限**：点击启动模拟时，若缺少 `SYSTEM_ALERT_WINDOW` 会跳转系统设置页
4. **设为模拟位置应用**：在开发者选项中将本应用设为"模拟位置应用"（`ACCESS_MOCK_LOCATION`）

### 7.5 使用流程

1. 打开 App → 地图主页
2. 在搜索框输入关键词 → 下拉选择 POI，或直接点击地图选点（红色标记）
3. 点击右下角绿色悬浮按钮 → 启动模拟（变红色停止按钮，地图出现蓝色"模拟定位位置"标记 + 悬浮锁图标）
4. 再次点击 → 停止模拟，恢复真实定位

---

## 8. 测试体系

### 8.1 单元测试（`src/test`）

| 测试类 | 覆盖内容 |
|--------|---------|
| `DefaultCheckInRepositoryTest` | 验证 `add()` 后 `checkIns` Flow 返回 1 条记录；使用 `FakeCheckInDao` 内存实现 |
| `CheckInViewModelTest` | 验证初始状态为 `Loading`；使用 `FakeCheckInRepository` |

使用 `kotlinx-coroutines-test` 的 `runTest`，Flow 用 `first()` 取首值断言。

### 8.2 仪器测试（`src/androidTest`）

| 测试类 | 覆盖内容 |
|--------|---------|
| `HiltTestRunner` | 自定义 `AndroidJUnitRunner`，替换为 `HiltTestApplication` |
| `TestDatabaseModule` | `@TestInstallIn` 替换 `DataModule`，注入 `FakeCheckInRepository` |
| `NavigationTest` | `@HiltAndroidTest`，验证导航后首屏出现 `fakeCheckIns.first()` 文本 |
| `CheckInScreenTest` | Compose UI 测试，验证列表首项存在并可点击 |

### 8.3 测试依赖注入

- 生产：`DataModule` 绑定 `DefaultCheckInRepository`
- 测试：`TestDatabaseModule` 用 `@TestInstallIn(replaces = [DataModule::class])` 绑定 `FakeCheckInRepository`
- `HiltTestRunner` 确保 Hilt 在测试环境用 `HiltTestApplication` 而非 `VirtualCheckIn`

---

## 9. 已知局限与改进方向

### 9.1 当前实现 vs PRD 愿景

仓库内 `PRD-VirtualCheckIn-AI-Studio.md` 描述的是 **2.0 愿景**，与当前代码差异显著：

| 维度 | 当前实现 | PRD 2.0 愿景 |
|------|---------|-------------|
| 地图引擎 | 高德 AMap | Google Maps SDK |
| AI 能力 | 无 | Gemini 自然语言搜索 + 智能轨迹 + 风险分析 |
| 数据同步 | 仅 Room 本地 | Firebase Firestore 云同步 |
| 认证 | 无 | Firebase Auth |
| 后台任务 | 无 | WorkManager 定时签到 |
| 签到管理 | 基础模板（仅 name 字段，未接入导航） | 完整 CRUD + 时间线 + 标签 |
| 坐标系 | GCJ-02 ↔ WGS-84 已实现 | 保留并增强 |

### 9.2 当前代码的待改进点

1. **导航不完整**：`CheckInScreen` 已实现但 `MainNavigation` 仅注册 `MapScreen`，签到功能不可达。
2. **签到数据模型过简**：`CheckIn` 实体只有 `name`，无坐标、时间、标签等字段（PRD 已规划完整结构）。
3. **反检测屏蔽效果有限**：`MockDetectionShieldProvider` 注册 `settings` authority 在多数设备被系统独占，清单注释已说明"best-effort"。
4. **`setIsFromMockProvider` 反射**：仅在 API < 31 有效，Android 12+ 已加强限制。
5. **Version Catalog 冗余声明**：`baidu-maps-*`、`amap-location` 已声明但未在 `build.gradle.kts` 引入。
6. **`FakeCheckInRepository.add` 抛 `NotImplementedError`**：测试用的 Fake 在调用写入时会崩溃，需注意仅用于只读场景。

---

*本文档基于代码库当前状态生成。如代码发生演进，请同步更新。*
