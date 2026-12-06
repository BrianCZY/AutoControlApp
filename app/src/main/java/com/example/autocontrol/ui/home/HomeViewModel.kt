package com.example.autocontrol.ui.home

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.autocontrol.AutoControlApplication
import com.example.autocontrol.data.ControlState
import com.example.autocontrol.data.GrayscaleTask
import com.example.autocontrol.data.PermissionManager
import com.example.autocontrol.data.SettingsRepository
import com.example.autocontrol.service.GrayscaleAccessibilityService
import com.example.autocontrol.service.GrayscaleSchedule
import com.example.autocontrol.service.OverlayManager
import com.example.autocontrol.service.Scheduler
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalTime

class HomeViewModel(
    private val application: Application,
    private val repository: SettingsRepository,
    private val permissionManager: PermissionManager,
) : ViewModel() {

    val state: StateFlow<ControlState> = repository.state.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ControlState()
    )

    /**
     * 一次性 UI 提示（Toast/Snackbar）。用带缓冲的 SharedFlow，
     * 让“立即应用灰度”的成败（尤其权限缺失原因）能直接反馈给用户，
     * 而不是像之前那样被直接丢弃、用户只能干等定时触发却不知为何无效。
     */
    private val _toast = MutableSharedFlow<String>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val toast: SharedFlow<String> = _toast.asSharedFlow()

    /**
     * 权限缺失时的跳转事件：通知 UI 切到「设置」页。
     * 按照产品约定，所有权限的查询与授权入口都收敛到设置页，首页只做提示 + 引导。
     */
    private val _openPermissionSettings = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val openPermissionSettings: SharedFlow<Unit> = _openPermissionSettings.asSharedFlow()

    /** 需要打开某个灰度任务详情页（新建成功后自动跳转） */
    private val _openTask = MutableSharedFlow<Int>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val openTask: SharedFlow<Int> = _openTask.asSharedFlow()

    fun toggleShutdown(enabled: Boolean) {
        viewModelScope.launch {
            repository.setShutdownEnabled(enabled)
            reschedule()
        }
    }

    fun toggleGrayscale(enabled: Boolean) {
        viewModelScope.launch {
            // 两条通道都没有才拦：悬浮窗权限（首选，授权一次长期有效）或无障碍服务
            if (enabled && !GrayscaleSchedule.canRender(application)) {
                repository.setGrayscaleEnabled(false)
                _toast.tryEmit("请先在「设置」页授予「显示在其他应用上层」权限，再开启灰度")
                _openPermissionSettings.tryEmit(Unit)
                reschedule()
                return@launch
            }

            // 先取当前配置（时段值不受开关影响），用于判断此刻是否处在灰度时段内
            val current = repository.state.first()
            repository.setGrayscaleEnabled(enabled)

            if (!enabled) {
                GrayscaleAccessibilityService.hide(application)
                OverlayManager.hide(application)
                _toast.tryEmit("已关闭屏幕灰度遮罩")
                reschedule()
                return@launch
            }

            // 开关 = 启用整套时段策略，而非立刻变灰：仅当此刻命中某个时段才显示
            if (GrayscaleSchedule.shouldShow(current)) {
                GrayscaleSchedule.apply(application, current)
                _toast.tryEmit("已开启屏幕灰度遮罩")
            } else {
                GrayscaleAccessibilityService.hide(application)
                OverlayManager.hide(application)
                if (current.grayscaleTasks.isEmpty()) {
                    _toast.tryEmit("已启用灰度，但还没有时段任务，请先新建时段")
                } else {
                    _toast.tryEmit("已启用灰度时段，将在 ${GrayscaleSchedule.describe(current)} 内自动变灰")
                }
            }
            if (!permissionManager.isExactAlarmGranted()) {
                _toast.tryEmit("定时灰度需先在「设置」页授予“精确闹钟”权限，否则到点不会自动切换")
            }
            reschedule()
        }
    }

    fun toggleNetwork(enabled: Boolean) {
        viewModelScope.launch {
            repository.setNetworkEnabled(enabled)
            reschedule()
        }
    }

    fun setShutdownTime(time: LocalTime) {
        viewModelScope.launch {
            repository.setShutdownTime(time)
            reschedule()
        }
    }

    /**
     * 新建一条灰度时段任务。
     *
     * 新建成功后通过 [openTask] 发出 id，让 UI 直接进入该任务的详情页——
     * 默认时间只是占位，用户下一步必然要调整时间与星期，跳进去能少点一次。
     */
    fun addGrayscaleTask(start: LocalTime = LocalTime.of(22, 0), end: LocalTime = LocalTime.of(7, 0)) {
        viewModelScope.launch {
            val current = repository.state.first()
            if (current.grayscaleTasks.size >= GrayscaleTask.MAX_TASKS) {
                _toast.tryEmit("最多只能添加 ${GrayscaleTask.MAX_TASKS} 个时段")
                return@launch
            }
            val id = repository.addGrayscaleTask(start, end)
            if (id == null) {
                _toast.tryEmit("新建时段失败，请重试")
                return@launch
            }
            reschedule()
            syncGrayscaleOverlay()
            _openTask.tryEmit(id)
        }
    }

    /** 删除指定时段任务；若正处在它的时段内，遮罩会随之收起 */
    fun deleteGrayscaleTask(id: Int) {
        viewModelScope.launch {
            repository.deleteGrayscaleTask(id)
            reschedule()
            syncGrayscaleOverlay()
        }
    }

    /**
     * 整体更新一条任务（详情页的时间/开关/星期都走这里）。
     *
     * 采用「整条替换」而不是分字段更新：详情页本身就是一次完整编辑，
     * 用户点保存时提交最终态，避免多次写盘导致的中间态闪烁。
     */
    fun updateGrayscaleTask(task: GrayscaleTask) {
        viewModelScope.launch {
            repository.updateGrayscaleTask(task)
            reschedule()
            syncGrayscaleOverlay()
        }
    }

    fun setNetworkStart(time: LocalTime) {
        viewModelScope.launch {
            repository.setNetworkStart(time)
            reschedule()
        }
    }

    fun setNetworkEnd(time: LocalTime) {
        viewModelScope.launch {
            repository.setNetworkEnd(time)
            reschedule()
        }
    }

    private suspend fun reschedule() {
        val current = repository.state.first()
        Scheduler.rescheduleAll(application, current)
    }

    /**
     * 按当前时间把灰罩校正到正确状态。
     * 供「改时段」与「回到前台」等时机调用，避免错过闹钟或改完配置后状态不一致。
     */
    suspend fun syncGrayscaleOverlay() {
        GrayscaleSchedule.apply(application, repository.state.first())
    }

    /** 供 UI 层（ON_RESUME）触发的一次性校正 */
    fun onResumeSync() {
        viewModelScope.launch { syncGrayscaleOverlay() }
    }

    companion object {
        fun factory(application: Application): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = application as AutoControlApplication
                HomeViewModel(application, app.settingsRepository, app.permissionManager)
            }
        }
    }
}
