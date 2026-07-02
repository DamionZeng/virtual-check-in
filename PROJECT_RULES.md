# 项目修改规则（必须遵守）

> 本文件是本项目的最高约束，任何代码修改（无论由开发者还是 AI 助手完成）都必须严格遵守。

## 核心不可变功能：虚拟定位

虚拟定位是本项目的**核心功能**，任何修改都**不得削弱、破坏或改变**其行为。

### 受保护文件

以下文件直接关系虚拟定位功能，修改时必须极其谨慎，**不得改变其核心逻辑**：

1. `app/src/main/java/com/example/virtualcheckin/service/MockLocationService.kt`
   - 模拟定位注入服务（核心）
2. `app/src/main/java/com/example/virtualcheckin/service/MockState.kt`
   - 注入状态管理（IDLE / INJECTING / ACTIVE / FAILED）
3. `app/src/main/java/com/example/virtualcheckin/util/CoordinateConverter.kt`
   - GCJ02 ↔ WGS84 坐标转换

### 必须保持的行为

1. **位置注入机制**：通过 `LocationManager.setTestProviderLocation` 向 GPS_PROVIDER 和 NETWORK_PROVIDER 注入 mock 位置。
2. **单线程注入**：只在主 Looper 上用一个 `Handler` 周期性注入（间隔约 1000ms ± 80ms 抖动），**不得**引入并发注入线程。
3. **稳定性**：
   - 高斯抖动（`nextGaussian()`），GPS σ≈0.8m，Network σ≈1.5m，位置始终锚定在 base 坐标附近，不漂移。
   - Network provider 相对 GPS 有固定 ~12m 偏移（一次性随机方向），不独立漂移。
   - speed = 0（打卡场景用户静止）。
4. **反检测**：
   - 尝试反射隐藏 `isFromMockProvider`（API < 31 有效，API 31+ 为系统限制无法绕过）。
   - **不注册 GNSS callback**（避免暴露真实卫星）。
   - **不主动注入 PASSIVE_PROVIDER**（它是被动接收的，主动注入会报 IllegalArgumentException）。
5. **生命周期**：
   - 启动：`startMocking` → `MockState.setInjecting()` → enableProvider → injectInitial（3 次）→ `setActive()` → 周期注入。
   - 停止：`stopMocking` → `MockState.setIdle()` → removeTestProvider（彻底清理，避免残留状态污染下次启动）。
6. **前台服务 + 悬浮窗**：运行期间为前台 Service 并显示可拖拽悬浮图标。
7. **坐标系**：UI 传入 GCJ02 坐标，Service 内部用 `CoordinateConverter.gcj02ToWgs84` 转为 WGS84 后注入（系统 provider 使用 WGS84）。

### 禁止的修改

- ❌ 不得移除或替换 `setTestProviderLocation` 注入机制。
- ❌ 不得引入多线程并发注入。
- ❌ 不得移除高斯抖动改回随机游走（会导致漂移被检测）。
- ❌ 不得重新注册 GNSS callback。
- ❌ 不得主动注入 PASSIVE_PROVIDER。
- ❌ 不得移除 `stopMocking` 中的 `removeTestProvider` 清理。
- ❌ 不得改变 GCJ02→WGS84 的坐标转换方向。

### 允许的修改

- ✅ 优化 UI 交互、加载状态、错误提示。
- ✅ 调整注入参数（间隔、抖动幅度）以提升稳定性，但须保持上述设计原则。
- ✅ 修复与虚拟定位无关的 bug。
- ✅ 新增不影响注入逻辑的辅助功能。

## 修改前检查清单

每次修改前请确认：
- [ ] 本次修改是否触及上述"受保护文件"？
- [ ] 若触及，是否改变了"必须保持的行为"中的任何一条？
- [ ] 若改变了核心行为，**立即停止**并与用户确认。

## 包名与签名约束

- debug 与 release **共用包名** `com.example.virtualcheckin`，**不得**添加 `applicationIdSuffix`。
- 共用同一个高德地图 Key（`AMAP_KEY`），**不得**拆分 debug/release 独立 Key。
