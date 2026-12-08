package com.example.autocontrol.ui.task

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.autocontrol.AutoControlApplication
import com.example.autocontrol.data.GrayscaleTask
import com.example.autocontrol.data.SettingsRepository
import com.example.autocontrol.service.GrayscaleSchedule
import com.example.autocontrol.service.Scheduler
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.LocalTime

/**
 * 灰度任务详情页的状态。
 *
 * 采用「编辑草稿 + 显式保存」而不是即时写入：
 * 用户同时改时间和星期时，中途状态可能一天都没选（[days] = 0），
 * 若实时落盘会出现「任务短暂失效、闹钟被全部取消又重排」的抖动。
 * 改为草稿后，只有点保存才会真正提交一次。
 */
data class TaskDetailState(
    val taskId: Int = 0,
    val name: String = "",
    val start: LocalTime = LocalTime.of(22, 0),
    val end: LocalTime = LocalTime.of(7, 0),
    val enabled: Boolean = true,
    val days: Int = GrayscaleTask.ALL_DAYS,
    /** 任务不存在（被删或 id 非法） */
    val missing: Boolean = false,
    /** 数据是否已从仓库加载完成，用于避免加载前用默认值覆盖 */
    val loaded: Boolean = false,
) {
    /** 一天都没选：不允许保存，否则任务永远不生效 */
    val daysInvalid: Boolean get() = days and GrayscaleTask.ALL_DAYS == 0

    val canSave: Boolean get() = loaded && !missing && !daysInvalid
}

class TaskDetailViewModel(
    private val application: Application,
    private val repository: SettingsRepository,
    private val taskId: Int,
) : ViewModel() {

    private val _state = MutableStateFlow(TaskDetailState(taskId = taskId))
    val state: StateFlow<TaskDetailState> = _state.asStateFlow()

    /** 保存/删除完成后通知 UI 关闭页面 */
    private val _finished = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val finished: SharedFlow<Unit> = _finished.asSharedFlow()

    init {
        viewModelScope.launch {
            val task = repository.state.first().grayscaleTasks.firstOrNull { it.id == taskId }
            if (task == null) {
                _state.value = TaskDetailState(taskId = taskId, missing = true, loaded = true)
            } else {
                _state.value = TaskDetailState(
                    taskId = task.id,
                    name = task.name,
                    start = task.start,
                    end = task.end,
                    enabled = task.enabled,
                    days = task.days,
                    loaded = true,
                )
            }
        }
    }

    fun setName(name: String) {
        // 限长避免撑爆卡片布局（卡片单行显示，超出会省略号）
        _state.value = _state.value.copy(name = name.take(MAX_NAME_LENGTH))
    }

    fun setStart(time: LocalTime) {
        _state.value = _state.value.copy(start = time)
    }

    fun setEnd(time: LocalTime) {
        _state.value = _state.value.copy(end = time)
    }

    fun setEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(enabled = enabled)
    }

    /** 切换某一天的选中态 */
    fun toggleDay(day: java.time.DayOfWeek) {
        val bit = GrayscaleTask.bitOf(day)
        val current = _state.value
        _state.value = current.copy(days = current.days xor bit)
    }

    /** 快捷选择：每天 / 工作日 / 周末 */
    fun selectDays(mask: Int) {
        _state.value = _state.value.copy(days = mask)
    }

    fun save() {
        val s = _state.value
        if (!s.canSave) return
        viewModelScope.launch {
            repository.updateGrayscaleTask(
                GrayscaleTask(
                    id = s.taskId,
                    name = s.name.trim(),
                    start = s.start,
                    end = s.end,
                    enabled = s.enabled,
                    days = s.days and GrayscaleTask.ALL_DAYS,
                )
            )
            rescheduleAndSync()
            _finished.tryEmit(Unit)
        }
    }

    fun delete() {
        viewModelScope.launch {
            repository.deleteGrayscaleTask(taskId)
            rescheduleAndSync()
            _finished.tryEmit(Unit)
        }
    }

    /** 配置变化后必须重排闹钟并校正遮罩，否则改动要等到下次心跳才生效 */
    private suspend fun rescheduleAndSync() {
        Scheduler.rescheduleAll(application, repository.state.first())
        GrayscaleSchedule.apply(application, repository.state.first())
    }

    companion object {
        /** 任务名长度上限，与卡片单行展示相匹配 */
        const val MAX_NAME_LENGTH = 24

        fun factory(application: Application, taskId: Int): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    val app = application as AutoControlApplication
                    TaskDetailViewModel(application, app.settingsRepository, taskId)
                }
            }
    }
}
