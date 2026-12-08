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
import com.example.autocontrol.service.GrayscaleSchedule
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
     * 新建一条灰度任务。
     *
     * 新建成功后通过 [openTask] 发出 id，让 UI 直接进入该任务的详情页——
     * 默认时间与名字只是占位，用户下一步必然要改，跳进去能少点一次。
     */
    fun addGrayscaleTask(
        start: LocalTime = GrayscaleTask.DEFAULT_START,
        end: LocalTime = GrayscaleTask.DEFAULT_END,
    ) {
        viewModelScope.launch {
            val current = repository.state.first()
            if (current.grayscaleTasks.size >= GrayscaleTask.MAX_TASKS) {
                _toast.tryEmit("最多只能添加 ${GrayscaleTask.MAX_TASKS} 个任务")
                return@launch
            }
            // 自动起名「任务 N」，取最小的未被占用的序号
            val id = repository.addGrayscaleTask(
                name = nextTaskName(current.grayscaleTasks),
                start = start,
                end = end,
            )
            if (id == null) {
                _toast.tryEmit("新建任务失败，请重试")
                return@launch
            }
            // 建了任务但没有绘制能力，任务永远不会生效，及时引导授权
            if (!GrayscaleSchedule.canRender(application)) {
                _toast.tryEmit("请先在「设置」页授予「显示在其他应用上层」权限，否则任务不会生效")
                _openPermissionSettings.tryEmit(Unit)
            }
            reschedule()
            syncGrayscaleOverlay()
            _openTask.tryEmit(id)
        }
    }

    /** 生成不与现有任务重名的默认名字 */
    private fun nextTaskName(tasks: List<GrayscaleTask>): String {
        val used = tasks.map { it.name }.toSet()
        var n = 1
        while (used.contains("任务 $n")) n++
        return "任务 $n"
    }

    /** 删除指定任务；若正处在它的时间区间内，遮罩会随之收起 */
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
     * 供「改时间」与「回到前台」等时机调用，避免错过闹钟或改完配置后状态不一致。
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
