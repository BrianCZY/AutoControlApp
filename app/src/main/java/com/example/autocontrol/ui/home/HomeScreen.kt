package com.example.autocontrol.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Brightness4
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.SignalCellularOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

// getValue/setValue 是 `var x by remember {}` 委托所必需的扩展，
// 正文不出现但编译器需要，不可当作未使用 import 删除。
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.autocontrol.R
import com.example.autocontrol.data.ControlState
import com.example.autocontrol.data.GrayscaleTask
import com.example.autocontrol.service.GrayscaleSchedule
import com.example.autocontrol.ui.components.ControlCard
import com.example.autocontrol.ui.components.ControlStatusRow
import com.example.autocontrol.ui.components.TagChip
import com.example.autocontrol.ui.components.TealSwitch
import com.example.autocontrol.ui.components.TimePickerDialog
import com.example.autocontrol.ui.components.TimeRangePickerField
import com.example.autocontrol.ui.theme.AutoControlTheme
import com.example.autocontrol.ui.theme.BgCard
import com.example.autocontrol.ui.theme.BgCardElevated
import com.example.autocontrol.ui.theme.BgChipGreen
import com.example.autocontrol.ui.theme.BrandTeal
import com.example.autocontrol.ui.theme.BgRoot
import com.example.autocontrol.ui.theme.Divider
import com.example.autocontrol.ui.theme.TextMuted
import com.example.autocontrol.ui.theme.TextPrimary
import com.example.autocontrol.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

private val TimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val DateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy年M月d日 EEEE", java.util.Locale.CHINA)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onGoToSettings: () -> Unit = {},
    onOpenTaskDetail: (Int) -> Unit = {},
) {
    val viewModel: HomeViewModel = viewModel(factory = HomeViewModel.factory(LocalAppContext.current))
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pickerTarget by rememberSaveable(stateSaver = TimePickerTargetSaver) {
        mutableStateOf<TimePickerTarget?>(null)
    }

    // 把灰度操作的成败（含权限缺失原因）以 Toast 形式即时反馈给用户
    LaunchedEffect(Unit) {
        viewModel.toast.collect { message ->
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    // 权限不满足时，授权入口统一在「设置」页，这里只负责把用户带过去
    LaunchedEffect(Unit) {
        viewModel.openPermissionSettings.collect { onGoToSettings() }
    }

    // 新建任务成功后直接进入其详情页，省去用户再点一次
    LaunchedEffect(Unit) {
        viewModel.openTask.collect { taskId -> onOpenTaskDetail(taskId) }
    }

    // 每次回到首页都按当前时间校正一次灰罩：
    // 兜住「系统延迟/错过闹钟」「锁屏期间跨过开始时间」等情形。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.onResumeSync()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 每 30 秒刷新一次“当前时间”，用于在卡片上标注任务是否正在生效。
    // 不依赖它来驱动灰罩（灰罩由闹钟+各入口校正），仅作展示，故刷新频率不必更高。
    // 用 LocalDateTime 而非 LocalTime：星期判定需要日期信息。
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = LocalDateTime.now()
            delay(30_000)
        }
    }

    HomeContent(
        state = state,
        now = now,
        contentPadding = contentPadding,
        onToggleShutdown = viewModel::toggleShutdown,
        onToggleNetwork = viewModel::toggleNetwork,
        onPickShutdownTime = { pickerTarget = TimePickerTarget.Shutdown(state.shutdownTime) },
        onAddGrayscaleTask = viewModel::addGrayscaleTask,
        onOpenGrayscaleTask = onOpenTaskDetail,
        onPickNetworkStart = { pickerTarget = TimePickerTarget.NetworkStart(state.networkStart) },
        onPickNetworkEnd = { pickerTarget = TimePickerTarget.NetworkEnd(state.networkEnd) },
    )

    pickerTarget?.let { target ->
        TimePickerDialog(
            initial = target.initial,
            onConfirm = { picked ->
                when (target) {
                    is TimePickerTarget.Shutdown -> viewModel.setShutdownTime(picked)
                    is TimePickerTarget.NetworkStart -> viewModel.setNetworkStart(picked)
                    is TimePickerTarget.NetworkEnd -> viewModel.setNetworkEnd(picked)
                }
                pickerTarget = null
            },
            onDismiss = { pickerTarget = null },
        )
    }
}

/**
 * 首页的**无状态**内容层。
 *
 * 从 [HomeScreen] 中拆分出来，目的有两个：
 * 1. 让 `@Preview` 能直接渲染整屏（预览环境里没有 ViewModel / DataStore）；
 * 2. 布局与状态解耦，便于测试不同的 [ControlState] 组合。
 *
 * 所有交互都通过回调向外抛，自身不持有任何可变状态。
 */
@Composable
fun HomeContent(
    state: ControlState,
    now: LocalDateTime,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onToggleShutdown: (Boolean) -> Unit = {},
    onToggleNetwork: (Boolean) -> Unit = {},
    onPickShutdownTime: () -> Unit = {},
    onAddGrayscaleTask: () -> Unit = {},
    onOpenGrayscaleTask: (Int) -> Unit = {},
    onPickNetworkStart: () -> Unit = {},
    onPickNetworkEnd: () -> Unit = {},
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BgRoot)
            .padding(contentPadding)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item { DateHeader() }
            item { Spacer(Modifier.height(2.dp)) }
            item { TitleBlock() }
            item { Spacer(Modifier.height(6.dp)) }

           /* item {
                ShutdownCard(
                    state = state,
                    onToggle = onToggleShutdown,
                    onPickTime = onPickShutdownTime,
                )
            }*/
            item {
                GrayscaleCard(
                    state = state,
                    now = now,
                    onAddTask = onAddGrayscaleTask,
                    onOpenTask = onOpenGrayscaleTask,
                )
            }
        /*    item {
                NetworkCard(
                    state = state,
                    onToggle = onToggleNetwork,
                    onPickStart = onPickNetworkStart,
                    onPickEnd = onPickNetworkEnd,
                )
            }*/
            item { Spacer(Modifier.height(20.dp)) }
        }
    }
}

@Composable
private fun DateHeader() {
    val today = rememberSaveable { LocalDate.now() }
    Text(
        text = today.format(DateFormatter),
        style = MaterialTheme.typography.bodyMedium,
        color = TextSecondary,
        modifier = Modifier.padding(top = 12.dp),
    )
}

@Composable
private fun TitleBlock() {
    Text(
        text = stringResource(R.string.home_title),
        style = MaterialTheme.typography.displaySmall,
        color = TextPrimary,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun ShutdownCard(
    state: ControlState,
    onToggle: (Boolean) -> Unit,
    onPickTime: () -> Unit,
) {
    ControlCard(
        icon = Icons.Filled.PowerSettingsNew,
        title = stringResource(R.string.shutdown_title),
        subtitle = stringResource(R.string.shutdown_subtitle),
    ) {
        ControlStatusRow(
            label = stringResource(R.string.shutdown_label),
            status = if (state.shutdownEnabled) stringResource(R.string.status_enabled) else stringResource(R.string.shutdown_status_disabled),
            trailing = { TealSwitch(checked = state.shutdownEnabled, onCheckedChange = onToggle) },
        )
        if (state.shutdownEnabled) {
            Spacer(Modifier.height(14.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Divider)
            )
            Spacer(Modifier.height(12.dp))
            TimeField(
                label = stringResource(R.string.shutdown_time_label),
                time = state.shutdownTime,
                onClick = onPickTime,
            )
        }
    }
}

/**
 * 灰度任务卡片区。
 *
 * 结构：任务卡片列表 + 「+ 新建任务」。
 *
 * 首页只做「一眼看清有哪些任务、各有没开」，编辑一律进详情页：
 * 卡片上不放开关、不放删除，避免误触，也让信息密度降到最低。
 */
@Composable
private fun GrayscaleCard(
    state: ControlState,
    now: LocalDateTime,
    onAddTask: () -> Unit,
    onOpenTask: (Int) -> Unit,
) {
    val tasks = state.grayscaleTasks
    val canAdd = tasks.size < GrayscaleTask.MAX_TASKS
    // 当前有任务正在生效时，用来说明"现在就变灰了"
    val activeId = GrayscaleSchedule.activeTask(state, now)?.id

    ControlCard(
        icon = Icons.Filled.Brightness4,
        title = stringResource(R.string.grayscale_title),
        subtitle = stringResource(R.string.grayscale_subtitle),
    ) {
        Spacer(Modifier.height(14.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Divider)
        )
        Spacer(Modifier.height(14.dp))

        if (tasks.isEmpty()) {
            Text(
                text = stringResource(R.string.grayscale_no_task_hint),
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
            )
            Spacer(Modifier.height(12.dp))
        } else {
            tasks.forEach { task ->
                TaskCard(
                    task = task,
                    isActive = activeId == task.id,
                    onClick = { onOpenTask(task.id) },
                )
                Spacer(Modifier.height(10.dp))
            }
        }

        AddTaskRow(onClick = onAddTask, enabled = canAdd)

        Spacer(Modifier.height(12.dp))
        TipRow(text = stringResource(R.string.grayscale_tip))
    }
}

/**
 * 单条任务卡片：只显示**名字、时间、开关状态**三项，整张可点进详情页。
 *
 * 起止时间用主字号（用户最常扫的信息），名字在上方作为标题；
 * 星期等次要信息留在详情页，首页不堆。
 */
@Composable
private fun TaskCard(
    task: GrayscaleTask,
    isActive: Boolean,
    onClick: () -> Unit,
) {
    val alpha = if (task.enabled) 1f else 0.5f
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(BgCardElevated)
            .border(
                width = if (isActive) 1.5.dp else 1.dp,
                color = if (isActive) BrandTeal.copy(alpha = 0.55f) else Divider,
                shape = RoundedCornerShape(14.dp),
            )
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        // 第一行：任务名 + 开关状态 + 右侧箭头
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = task.displayName(),
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary.copy(alpha = alpha),
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            EnabledBadge(enabled = task.enabled, isActive = isActive)
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = TextMuted.copy(alpha = alpha),
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        // 第二行：时间区间
        Text(
            text = buildTimeRangeText(task),
            style = MaterialTheme.typography.bodyMedium,
            color = TextMuted.copy(alpha = alpha),
        )
    }
}

/**
 * 任务的开关状态徽标（只读）。
 *
 * 用文字而非开关控件：卡片整体是「进入详情」的按钮，
 * 里面再嵌一个可点开关会让点击语义变得含糊（点这里是开还是进详情？）。
 */
@Composable
private fun EnabledBadge(enabled: Boolean, isActive: Boolean) {
    when {
        !enabled -> TagChip(
            text = stringResource(R.string.grayscale_task_badge_off),
            background = Divider,
            contentColor = TextMuted,
        )
        // 已启用且此刻正在生效：额外强调，让用户知道"现在屏幕就该是灰的"
        isActive -> TagChip(
            text = stringResource(R.string.grayscale_task_badge_active),
            background = BgChipGreen,
            contentColor = BrandTeal,
        )
        else -> TagChip(
            text = stringResource(R.string.grayscale_task_badge_on),
            background = BgChipGreen,
            contentColor = BrandTeal,
        )
    }
}

/** 任务名兜底：用户可能把名字清空 */
@Composable
private fun GrayscaleTask.displayName(): String =
    name.ifBlank { stringResource(R.string.grayscale_task_untitled) }

/** "22:00 → 07:00"，跨午夜时补「次日」避免误读 */
@Composable
private fun buildTimeRangeText(task: GrayscaleTask): String {
    val start = task.start.format(TimeFormatter)
    val end = task.end.format(TimeFormatter)
    return if (task.crossesMidnight) {
        stringResource(R.string.grayscale_time_range_cross_midnight, start, end)
    } else if (task.isAllDay) {
        stringResource(R.string.grayscale_time_range_all_day)
    } else {
        stringResource(R.string.grayscale_time_range_same_day, start, end)
    }
}

/** 「+ 新建任务」：虚线感的次级操作，不与卡片抢视觉重量 */
@Composable
private fun AddTaskRow(onClick: () -> Unit, enabled: Boolean) {
    val contentColor = if (enabled) BrandTeal else TextMuted
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (enabled) BgChipGreen else Color.Transparent)
            .border(
                width = 1.dp,
                color = if (enabled) BrandTeal.copy(alpha = 0.35f) else Divider,
                shape = RoundedCornerShape(14.dp),
            )
            .clickable(enabled = enabled) { onClick() }
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.Add,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(19.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = stringResource(
                if (enabled) R.string.grayscale_add_task else R.string.grayscale_task_limit_reached
            ),
            style = MaterialTheme.typography.labelLarge,
            color = contentColor,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun NetworkCard(
    state: ControlState,
    onToggle: (Boolean) -> Unit,
    onPickStart: () -> Unit,
    onPickEnd: () -> Unit,
) {
    ControlCard(
        icon = Icons.Filled.SignalCellularOff,
        title = stringResource(R.string.network_title),
        subtitle = stringResource(R.string.network_subtitle),
    ) {
        ControlStatusRow(
            label = stringResource(R.string.network_label),
            status = if (state.networkEnabled) stringResource(R.string.status_enabled) else stringResource(R.string.network_status_disabled),
            trailing = { TealSwitch(checked = state.networkEnabled, onCheckedChange = onToggle) },
        )
        if (state.networkEnabled) {
            Spacer(Modifier.height(16.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Divider)
            )
            Spacer(Modifier.height(14.dp))
            TimeRangePickerField(
                start = state.networkStart,
                end = state.networkEnd,
                onPickStart = onPickStart,
                onPickEnd = onPickEnd,
                label = stringResource(R.string.network_time_range_label),
                summaryHint = stringResource(R.string.network_time_summary_hint),
            )
        }
    }
}

@Composable
private fun TimeField(
    label: String,
    time: LocalTime,
    onClick: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = TextPrimary,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(BgCard)
                .border(1.dp, Divider, RoundedCornerShape(12.dp))
                .clickable { onClick() }
                .padding(vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = time.format(TimeFormatter),
                style = MaterialTheme.typography.titleLarge,
                color = TextPrimary,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun TipRow(
    text: String,
    warning: Boolean = false,
    onClick: (() -> Unit)? = null,
    actionText: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = if (warning) "⚠️" else "💡",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.width(8.dp))
        if (onClick != null && actionText != null) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = if (warning) androidx.compose.ui.graphics.Color(0xFFE0A44A) else TextSecondary,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = actionText,
                style = MaterialTheme.typography.bodySmall,
                color = androidx.compose.ui.graphics.Color(0xFF2BB6A6),
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable { onClick() },
            )
        } else {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = if (warning) androidx.compose.ui.graphics.Color(0xFFE0A44A) else TextSecondary,
            )
        }
    }
}

// ------- Time picker dialog -------

private sealed class TimePickerTarget {
    abstract val initial: LocalTime
    data class Shutdown(override val initial: LocalTime) : TimePickerTarget()
    data class NetworkStart(override val initial: LocalTime) : TimePickerTarget()
    data class NetworkEnd(override val initial: LocalTime) : TimePickerTarget()
}

private val TimePickerTargetSaver: Saver<TimePickerTarget?, String> = Saver(
    save = { target ->
        when (target) {
            null -> "null"
            is TimePickerTarget.Shutdown -> "shutdown:${target.initial.hour}:${target.initial.minute}"
            is TimePickerTarget.NetworkStart -> "nstart:${target.initial.hour}:${target.initial.minute}"
            is TimePickerTarget.NetworkEnd -> "nend:${target.initial.hour}:${target.initial.minute}"
        }
    },
    restore = { saved ->
        when (saved) {
            "null" -> null
            else -> {
                val parts = saved.split(":")
                when (parts.getOrNull(0)) {
                    "shutdown" -> TimePickerTarget.Shutdown(parts.timeAt(1, 2))
                    "nstart" -> TimePickerTarget.NetworkStart(parts.timeAt(1, 2))
                    "nend" -> TimePickerTarget.NetworkEnd(parts.timeAt(1, 2))
                    else -> null
                }
            }
        }
    }
)

/** 从 Saver 字符串里安全取出 "HH:mm"；任一段非法则回退到 00:00，避免恢复崩溃 */
private fun List<String>.timeAt(hourIndex: Int, minuteIndex: Int): LocalTime {
    val h = getOrNull(hourIndex)?.toIntOrNull()?.coerceIn(0, 23) ?: 0
    val m = getOrNull(minuteIndex)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
    return LocalTime.of(h, m)
}

// ======================= Compose 预览 =======================
//
// 预览直接渲染无状态的 [HomeContent]，因此不需要 ViewModel / DataStore / 系统权限。
// 在 Android Studio 中打开本文件，切到 Split / Design 即可看到各状态。

/** 默认形态：一条 22:00~07:00 的夜间任务 */
private val PreviewNightState = ControlState()

/** 多条任务：检查列表变长后的间距与卡片对齐 */
private fun previewMultiTaskState() = ControlState(
    grayscaleTasks = listOf(
        GrayscaleTask(1, "夜间护眼", LocalTime.of(22, 0), LocalTime.of(7, 0)),
        GrayscaleTask(2, "午休", LocalTime.of(12, 0), LocalTime.of(13, 30)),
        GrayscaleTask(3, "通勤路上", LocalTime.of(18, 0), LocalTime.of(19, 0), enabled = false),
    ),
)

/** 没有任何任务：检查空态提示与「+ 新建任务」 */
private fun previewNoTaskState() = ControlState(grayscaleTasks = emptyList())

/** 任务名超长：检查单行省略是否生效 */
private fun previewLongNameState() = ControlState(
    grayscaleTasks = listOf(
        GrayscaleTask(1, "每天晚上的长时间护眼模式任务", LocalTime.of(22, 0), LocalTime.of(7, 0)),
    ),
)

/** 默认形态：一条夜间任务，此刻正处于其时间区间内 */
@Preview(
    name = "首页 · 夜间任务生效中",
    group = "首页",
    showBackground = true,
    backgroundColor = 0xFF0B1220,
    device = "spec:width=393dp,height=851dp,dpi=440",
)
@Composable
private fun HomePreview_GrayscaleOnly() {
    AutoControlTheme {
        HomeContent(state = PreviewNightState, now = LocalDateTime.of(2026, 11, 29, 23, 0))
    }
}

/** 当前不在任何任务的时间区间内（白天）：卡片仍显示「已开启」，只是没生效 */
@Preview(
    name = "首页 · 不在任务时间内",
    group = "首页",
    showBackground = true,
    backgroundColor = 0xFF0B1220,
    device = "spec:width=393dp,height=851dp,dpi=440",
)
@Composable
private fun HomePreview_GrayscaleWaiting() {
    AutoControlTheme {
        HomeContent(state = PreviewNightState, now = LocalDateTime.of(2026, 11, 29, 14, 0))
    }
}

/** 多条任务（含一条已关闭）：验证列表间距、卡片对齐与状态徽标 */
@Preview(
    name = "首页 · 多个任务",
    group = "首页",
    showBackground = true,
    backgroundColor = 0xFF0B1220,
    device = "spec:width=393dp,height=1100dp,dpi=440",
)
@Composable
private fun HomePreview_MultiTask() {
    AutoControlTheme {
        HomeContent(state = previewMultiTaskState(), now = LocalDateTime.of(2026, 11, 29, 12, 30))
    }
}

/** 无任务空态：验证空提示与「+ 新建任务」按钮 */
@Preview(
    name = "首页 · 无任务",
    group = "首页",
    showBackground = true,
    backgroundColor = 0xFF0B1220,
    device = "spec:width=393dp,height=851dp,dpi=440",
)
@Composable
private fun HomePreview_NoTask() {
    AutoControlTheme {
        HomeContent(state = previewNoTaskState(), now = LocalDateTime.of(2026, 11, 29, 12, 30))
    }
}

/** 任务名超长：验证单行省略号，不应撑破卡片 */
@Preview(
    name = "首页 · 任务名超长",
    group = "首页",
    showBackground = true,
    backgroundColor = 0xFF0B1220,
    device = "spec:width=393dp,height=851dp,dpi=440",
)
@Composable
private fun HomePreview_LongName() {
    AutoControlTheme {
        HomeContent(state = previewLongNameState(), now = LocalDateTime.of(2026, 11, 29, 23, 10))
    }
}
