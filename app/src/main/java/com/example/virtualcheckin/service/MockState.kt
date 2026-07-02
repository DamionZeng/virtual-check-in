package com.example.virtualcheckin.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Mock 注入状态。用于 UI 与 Service 之间通信：
 * - IDLE：未启动
 * - INJECTING：正在注入初始位置（UI 显示 loading）
 * - ACTIVE：注入成功，mock 位置已生效
 * - FAILED：注入失败（如未选择模拟位置应用）
 */
enum class MockStatus { IDLE, INJECTING, ACTIVE, FAILED }

/**
 * 单例状态持有者。Service 更新状态，UI 观察状态切换 loading。
 */
object MockState {
    private val _status = MutableStateFlow(MockStatus.IDLE)
    val status: StateFlow<MockStatus> = _status.asStateFlow()

    fun setInjecting() { _status.value = MockStatus.INJECTING }
    fun setActive() { _status.value = MockStatus.ACTIVE }
    fun setFailed() { _status.value = MockStatus.FAILED }
    fun setIdle() { _status.value = MockStatus.IDLE }

    /** 是否处于加载中（注入中或刚启动尚未确认成功） */
    val isLoading: Boolean get() = _status.value == MockStatus.INJECTING
}
