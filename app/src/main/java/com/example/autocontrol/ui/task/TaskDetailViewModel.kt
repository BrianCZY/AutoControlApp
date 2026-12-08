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
import java.time.DayOfWeek
import java.time.LocalTime

/**
 * 灰度任务详情页的状态。
 *
 * 采用「编辑草稿 + 显式保存」：页面里改的一切只存在于内存，
 * **只有点保存才会写库**。这样有三个好处：
 * 1. 新建任务时不会因为点开就凭空多出一条记录；
 * 2. 中途状态（例如临时一天都没选）不会真的落盘，避免任务短暂失效、闹钟反复重排；
 * 3. 用户放弃修改时，原任务保持不变。
 */
data class TaskDetailState(
    /** 编辑中的任务 id；[isNew] 为 true 时为 0（尚未分配） */
    val taskId: Int = 0,
    val name: String = "",
    val start: LocalTime = GrayscaleTask.DEFAULT_START,
    val end: LocalTime = GrayscaleTask.DEFAULT_END,
    val enabled: Boolean = true,
    val days: Int = GrayscaleTask.ALL_DAYS,
    /** 新建模式：保存时才真正创建 */
    val isNew: Boolean = false,
    /** 编辑模式下任务不存在（被删或 id 非法） */
    val missing: Boolean = false,
    /** 数据是否已从仓库加载完成，用于避免加载前用默认值覆盖 */
    val loaded: Boolean = false,
    /** 是否存在未保存的修改。用于返回时提示，避免辛苦填的内容被误丢 */
    val dirty: Boolean = false,
    /** 已达任务数量上限（新建模式下保存会被拒） */
    val limitReached: Boolean = false,
) {
    /** 一天都没选：不允许保存，否则任务永远不生效 */
    val daysInvalid: Boolean get() = days and GrayscaleTask.ALL_DAYS == 0

    val canSave: Boolean
        get() = loaded && !missing && !daysInvalid && !(isNew && limitReached)
}

class TaskDetailViewModel(
    private val application: Application,
    private val repository: SettingsRepository,
    private val taskId: Int,
) : ViewModel() {

    /** true = 新建（taskId 无意义），false = 编辑已有任务 */
    private val isNew = taskId <= 0

    /**
     * 进入页面时的基线快照，用于判断 dirty。
     *
     * 新建与编辑统一用同一套逻辑：无论是「已有任务的原始值」还是
     * 「新建时的默认草稿」，都先把当时的状态记下来，之后任何字段偏离它即为已修改。
     * 这样不必为两种模式各写一套判定，也就不会出现某个字段漏判。
     */
    private var baseline: TaskDetailState? = null

    private val _state = MutableStateFlow(TaskDetailState(isNew = isNew))
    val state: StateFlow<TaskDetailState> = _state.asStateFlow()

    /** 保存/删除完成后通知 UI 关闭页面 */
    private val _finished = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val finished: SharedFlow<Unit> = _finished.asSharedFlow()

    /** 一次性提示（上限、失败等） */
    private val _toast = MutableSharedFlow<String>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val toast: SharedFlow<String> = _toast.asSharedFlow()

    init {
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        val tasks = repository.state.first().grayscaleTasks
        if (isNew) {
            // 新建：给一份默认草稿，名字自动取「任务 N」。
            // 注意这里**不写库**——用户点保存才创建。
            val draft = TaskDetailState(
                name = nextTaskName(tasks),
                isNew = true,
                loaded = true,
                limitReached = tasks.size >= GrayscaleTask.MAX_TASKS,
            )
            baseline = draft
            _state.value = draft
            return
        }
        val task = tasks.firstOrNull { it.id == taskId }
        if (task == null) {
            _state.value = TaskDetailState(
                taskId = taskId,
                missing = true,
                loaded = true,
            )
            return
        }
        val loaded = TaskDetailState(
            taskId = task.id,
            name = task.name,
            start = task.start,
            end = task.end,
            enabled = task.enabled,
            days = task.days,
            loaded = true,
        )
        baseline = loaded
        _state.value = loaded
    }

    /** 生成不与现有任务重名的默认名字 */
    private fun nextTaskName(tasks: List<GrayscaleTask>): String {
        val used = tasks.map { it.name }.toSet()
        var n = 1
        while (used.contains("任务 $n")) n++
        return "任务 $n"
    }

    fun setName(name: String) {
        mutate { it.copy(name = name.take(MAX_NAME_LENGTH)) }
    }

    fun setStart(time: LocalTime) = mutate { it.copy(start = time) }

    fun setEnd(time: LocalTime) = mutate { it.copy(end = time) }

    fun setEnabled(enabled: Boolean) = mutate { it.copy(enabled = enabled) }

    /** 切换某一天的选中态 */
    fun toggleDay(day: DayOfWeek) {
        val bit = GrayscaleTask.bitOf(day)
        mutate { it.copy(days = it.days xor bit) }
    }

    /** 快捷选择：每天 / 工作日 / 周末 */
    fun selectDays(mask: Int) = mutate { it.copy(days = mask) }

    /** 统一入口：任何修改都重算 dirty，避免漏掉某个字段 */
    private fun mutate(block: (TaskDetailState) -> TaskDetailState) {
        val next = block(_state.value)
        _state.value = next.copy(dirty = isDirty(next))
    }

    /** 与基线快照逐字段比较。字段少且都是值类型，直接比即可 */
    private fun isDirty(s: TaskDetailState): Boolean {
        val b = baseline ?: return false
        return s.name != b.name ||
            s.start != b.start ||
            s.end != b.end ||
            s.enabled != b.enabled ||
            s.days != b.days
    }

    fun save() {
        val s = _state.value
        if (!s.canSave) return
        viewModelScope.launch {
            if (isNew) {
                val tasks = repository.state.first().grayscaleTasks
                if (tasks.size >= GrayscaleTask.MAX_TASKS) {
                    _state.value = _state.value.copy(limitReached = true)
                    _toast.tryEmit("最多只能添加 ${GrayscaleTask.MAX_TASKS} 个任务")
                    return@launch
                }
                val id = repository.addGrayscaleTask(
                    name = s.name.trim(),
                    start = s.start,
                    end = s.end,
                    enabled = s.enabled,
                    days = s.days and GrayscaleTask.ALL_DAYS,
                )
                if (id == null) {
                    _toast.tryEmit("新建任务失败，请重试")
                    return@launch
                }
                // 没有绘制能力时任务永远不会生效，及时引导授权
                if (!GrayscaleSchedule.canRender(application)) {
                    _toast.tryEmit("请先在「设置」页授予「显示在其他应用上层」权限，否则任务不会生效")
                }
            } else {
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
            }
            rescheduleAndSync()
            _finished.tryEmit(Unit)
        }
    }

    fun delete() {
        // 新建模式下没有可删的记录
        if (isNew) return
        viewModelScope.launch {
            repository.deleteGrayscaleTask(taskId)
            rescheduleAndSync()
            _finished.tryEmit(Unit)
        }
    }

    /**
     * 配置变化后必须重排闹钟并校正遮罩，否则改动要等到下次心跳才生效。
     *
     * 用 [SettingsRepository.readFresh] 而不是 `state.first()`：
     * 写操作刚返回时 StateFlow 可能还没跟上，读到旧值会把闹钟排错时间。
     */
    private suspend fun rescheduleAndSync() {
        val latest = repository.readFresh()
        Scheduler.rescheduleAll(application, latest)
        GrayscaleSchedule.apply(application, latest)
    }

    companion object {
        /** 任务名长度上限，与卡片单行展示相匹配 */
        const val MAX_NAME_LENGTH = 24

        /** 新建模式的路由参数：非正数即代表新建 */
        const val NEW_TASK_ID = 0

        fun factory(application: Application, taskId: Int): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    val app = application as AutoControlApplication
                    TaskDetailViewModel(application, app.settingsRepository, taskId)
                }
            }
    }
}
