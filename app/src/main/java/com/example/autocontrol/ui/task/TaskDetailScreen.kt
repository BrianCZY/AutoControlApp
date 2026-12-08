package com.example.autocontrol.ui.task

import android.widget.Toast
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.autocontrol.R
import com.example.autocontrol.data.GrayscaleTask
import com.example.autocontrol.ui.components.TealSwitch
import com.example.autocontrol.ui.components.TimePickerDialog
import com.example.autocontrol.ui.components.TimePill
import com.example.autocontrol.ui.home.LocalAppContext
import com.example.autocontrol.ui.theme.AutoControlTheme
import com.example.autocontrol.ui.theme.BgCard
import com.example.autocontrol.ui.theme.BgChipGreen
import com.example.autocontrol.ui.theme.BgChipRed
import com.example.autocontrol.ui.theme.BgRoot
import com.example.autocontrol.ui.theme.BrandTeal
import com.example.autocontrol.ui.theme.Divider
import com.example.autocontrol.ui.theme.StatusRed
import com.example.autocontrol.ui.theme.TextMuted
import com.example.autocontrol.ui.theme.TextOnBrand
import com.example.autocontrol.ui.theme.TextPrimary
import com.example.autocontrol.ui.theme.TextSecondary
import java.time.DayOfWeek
import java.time.LocalTime

/**
 * 灰度任务详情页。
 *
 * 可编辑：起止时间、任务开关、生效星期（周一~周日多选）。
 * 删除也放在这里——卡片上只留入口，避免首页误触。
 */
@Composable
fun TaskDetailScreen(
    taskId: Int,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onBack: () -> Unit = {},
) {
    val viewModel: TaskDetailViewModel = viewModel(
        factory = TaskDetailViewModel.factory(LocalAppContext.current, taskId)
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // 保存或删除后自动返回
    LaunchedEffect(Unit) {
        viewModel.finished.collect { onBack() }
    }

    // 上限/失败等一次性提示
    LaunchedEffect(Unit) {
        viewModel.toast.collect { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }

    // 返回时的未保存确认：草稿模式下改动只在内存，直接返回就丢了
    var confirmDiscard by remember { mutableStateOf(false) }
    val requestBack: () -> Unit = {
        if (state.dirty) confirmDiscard = true else onBack()
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(stringResource(R.string.task_discard_title)) },
            text = { Text(stringResource(R.string.task_discard_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    onBack()
                }) {
                    Text(stringResource(R.string.task_discard_confirm), color = StatusRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) {
                    Text(stringResource(R.string.action_continue_edit))
                }
            },
            containerColor = BgCard,
        )
    }

    TaskDetailContent(
        state = state,
        contentPadding = contentPadding,
        onBack = requestBack,
        onNameChange = viewModel::setName,
        onStartChange = viewModel::setStart,
        onEndChange = viewModel::setEnd,
        onEnabledChange = viewModel::setEnabled,
        onToggleDay = viewModel::toggleDay,
        onSelectDays = viewModel::selectDays,
        onSave = {
            if (!state.canSave) {
                val msg = when {
                    state.daysInvalid -> R.string.task_save_blocked_no_day
                    state.isNew && state.limitReached -> R.string.grayscale_task_limit_reached
                    else -> R.string.task_save_blocked_generic
                }
                Toast.makeText(context, context.getString(msg), Toast.LENGTH_SHORT).show()
            } else {
                viewModel.save()
            }
        },
        onDelete = viewModel::delete,
    )
}

/**
 * 详情页的无状态内容层，供预览直接渲染。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskDetailContent(
    state: TaskDetailState,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onBack: () -> Unit = {},
    onNameChange: (String) -> Unit = {},
    onStartChange: (LocalTime) -> Unit = {},
    onEndChange: (LocalTime) -> Unit = {},
    onEnabledChange: (Boolean) -> Unit = {},
    onToggleDay: (DayOfWeek) -> Unit = {},
    onSelectDays: (Int) -> Unit = {},
    onSave: () -> Unit = {},
    onDelete: () -> Unit = {},
) {
    var picking by remember { mutableStateOf<PickTarget?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgRoot)
            .padding(contentPadding)
    ) {
        // 顶部栏固定在页面顶部：无论列表滚到哪里，返回入口都不会消失。
        // 这是「独立页面」与「内嵌区块」最直观的区别。
        DetailHeader(onBack = onBack)

        if (state.missing) {
            Text(
                text = stringResource(R.string.task_missing),
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            // 任务已被删除：没有可编辑内容，也就不需要保存栏
            return@Column
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {

            // ---- 任务名 ----
            item {
                SectionCard(title = stringResource(R.string.task_name_section)) {
                    OutlinedTextField(
                        value = state.name,
                        onValueChange = onNameChange,
                        placeholder = {
                            Text(
                                text = stringResource(R.string.task_name_placeholder),
                                style = MaterialTheme.typography.bodyLarge,
                                color = TextMuted,
                            )
                        },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = BrandTeal,
                            unfocusedBorderColor = Divider,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            cursorColor = BrandTeal,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // ---- 时间 ----
            item {
                SectionCard(title = stringResource(R.string.task_time_section)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TimePill(
                            time = state.start,
                            onClick = { picking = PickTarget.Start },
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = stringResource(R.string.grayscale_to),
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextMuted,
                            modifier = Modifier.padding(horizontal = 10.dp),
                        )
                        TimePill(
                            time = state.end,
                            onClick = { picking = PickTarget.End },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = if (state.start.isAfter(state.end)) {
                            stringResource(R.string.task_cross_midnight_hint)
                        } else {
                            stringResource(R.string.task_same_day_hint)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted,
                    )
                }
            }

            // ---- 启用 ----
            item {
                SectionCard(title = stringResource(R.string.task_enable_section)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.task_enable_label),
                                style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = stringResource(R.string.task_enable_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                        TealSwitch(checked = state.enabled, onCheckedChange = onEnabledChange)
                    }
                }
            }

            // ---- 星期 ----
            item {
                SectionCard(title = stringResource(R.string.task_days_section)) {
                    DaySelector(
                        days = state.days,
                        onToggleDay = onToggleDay,
                        onSelectDays = onSelectDays,
                    )
                    if (state.daysInvalid) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.task_days_empty_warning),
                            style = MaterialTheme.typography.bodySmall,
                            color = StatusRed,
                        )
                    }
                }
            }

            // ---- 删除 ----（仅编辑已有任务时出现；新建尚未创建，无意义）
            if (!state.isNew) {
                item { DeleteRow(onClick = { confirmDelete = true }) }
            }

            item { Spacer(Modifier.height(8.dp)) }
        }

        // 保存栏作为 Column 的最后一个子项，而不是悬浮覆盖在列表上方：
        // 这样长列表滚到底时，最后一项不会被它遮住。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(BgRoot)
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            SaveButton(enabled = state.canSave, onClick = onSave)
        }
    }

    picking?.let { target ->
        TimePickerDialog(
            initial = if (target == PickTarget.Start) state.start else state.end,
            onConfirm = { picked ->
                if (target == PickTarget.Start) onStartChange(picked) else onEndChange(picked)
                picking = null
            },
            onDismiss = { picking = null },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.grayscale_task_delete_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.grayscale_task_delete_message,
                        "%02d:%02d".format(state.start.hour, state.start.minute),
                        "%02d:%02d".format(state.end.hour, state.end.minute),
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete()
                }) {
                    Text(stringResource(R.string.action_delete), color = StatusRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
            containerColor = BgCard,
        )
    }
}

private enum class PickTarget { Start, End }

@Composable
private fun DetailHeader(onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable { onBack() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.action_back),
                tint = TextPrimary,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = stringResource(R.string.task_detail_title),
            style = MaterialTheme.typography.displaySmall,
            color = TextPrimary,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** 统一的分组卡片：标题 + 内容 */
@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(BgCard)
            .border(1.dp, Divider, RoundedCornerShape(20.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
        )
        Spacer(Modifier.height(10.dp))
        content()
    }
}

/**
 * 星期选择：7 个圆形按钮 + 三个快捷组合。
 *
 * 用固定顺序（周一..周日）而非 Locale 顺序：中国习惯周一开头，
 * 且顺序固定能让肌肉记忆生效。
 */
@Composable
private fun DaySelector(
    days: Int,
    onToggleDay: (DayOfWeek) -> Unit,
    onSelectDays: (Int) -> Unit,
) {
    val order = listOf(
        DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY,
        DayOfWeek.FRIDAY, DayOfWeek.SATURDAY, DayOfWeek.SUNDAY,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        order.forEach { day ->
            val selected = (days and GrayscaleTask.bitOf(day)) != 0
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) BrandTeal else BgRoot)
                    .border(
                        width = 1.dp,
                        color = if (selected) BrandTeal else Divider,
                        shape = RoundedCornerShape(10.dp),
                    )
                    .clickable { onToggleDay(day) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(dayShortRes(day)),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) TextOnBrand else TextSecondary,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }

    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        QuickChip(
            text = stringResource(R.string.task_days_quick_everyday),
            active = days == GrayscaleTask.ALL_DAYS,
            onClick = { onSelectDays(GrayscaleTask.ALL_DAYS) },
        )
        QuickChip(
            text = stringResource(R.string.task_days_quick_weekdays),
            active = days == GrayscaleTask.WEEKDAYS,
            onClick = { onSelectDays(GrayscaleTask.WEEKDAYS) },
        )
        QuickChip(
            text = stringResource(R.string.task_days_quick_weekend),
            active = days == GrayscaleTask.WEEKEND,
            onClick = { onSelectDays(GrayscaleTask.WEEKEND) },
        )
    }
}

@Composable
private fun QuickChip(text: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) BgChipGreen else Color.Transparent)
            .border(1.dp, if (active) BrandTeal.copy(alpha = 0.4f) else Divider, RoundedCornerShape(50))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = if (active) BrandTeal else TextSecondary,
        )
    }
}

/** 单个汉字星期标签，比「周一」更省空间，7 个并排不挤 */
private fun dayShortRes(day: DayOfWeek): Int = when (day) {
    DayOfWeek.MONDAY -> R.string.day_mon_short
    DayOfWeek.TUESDAY -> R.string.day_tue_short
    DayOfWeek.WEDNESDAY -> R.string.day_wed_short
    DayOfWeek.THURSDAY -> R.string.day_thu_short
    DayOfWeek.FRIDAY -> R.string.day_fri_short
    DayOfWeek.SATURDAY -> R.string.day_sat_short
    DayOfWeek.SUNDAY -> R.string.day_sun_short
}

@Composable
private fun DeleteRow(onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(BgChipRed)
            .clickable { onClick() }
            .padding(vertical = 13.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Outlined.DeleteOutline,
            contentDescription = null,
            tint = StatusRed,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = stringResource(R.string.task_delete),
            style = MaterialTheme.typography.labelLarge,
            color = StatusRed,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun SaveButton(enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (enabled) BrandTeal else BgCard)
            .clickable(enabled = enabled) { onClick() }
            .padding(vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.action_save),
            style = MaterialTheme.typography.labelLarge,
            color = if (enabled) TextOnBrand else TextMuted,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

// ======================= Compose 预览 =======================

private val PreviewTask = TaskDetailState(
    taskId = 1,
    name = "夜间护眼",
    start = LocalTime.of(22, 0),
    end = LocalTime.of(7, 0),
    enabled = true,
    days = GrayscaleTask.WEEKDAYS,
    loaded = true,
)

@Preview(
    name = "任务详情 · 工作日夜间",
    group = "任务详情",
    showBackground = true,
    backgroundColor = 0xFF0B1220,
    device = "spec:width=393dp,height=900dp,dpi=440",
)
@Composable
private fun TaskDetailPreview_Weekdays() {
    AutoControlTheme { TaskDetailContent(state = PreviewTask) }
}

/** 一天都没选：保存按钮应禁用并给出红字提示 */
@Preview(
    name = "任务详情 · 未选星期",
    group = "任务详情",
    showBackground = true,
    backgroundColor = 0xFF0B1220,
    device = "spec:width=393dp,height=900dp,dpi=440",
)
@Composable
private fun TaskDetailPreview_NoDay() {
    AutoControlTheme { TaskDetailContent(state = PreviewTask.copy(days = 0)) }
}

/** 已停用 + 跨午夜 */
@Preview(
    name = "任务详情 · 已停用",
    group = "任务详情",
    showBackground = true,
    backgroundColor = 0xFF0B1220,
    device = "spec:width=393dp,height=900dp,dpi=440",
)
@Composable
private fun TaskDetailPreview_Disabled() {
    AutoControlTheme {
        TaskDetailContent(
            state = PreviewTask.copy(enabled = false, days = GrayscaleTask.WEEKEND),
        )
    }
}

/** 新建模式：没有删除行，标题同样是「任务详情」，保存才会创建 */
@Preview(
    name = "任务详情 · 新建",
    group = "任务详情",
    showBackground = true,
    backgroundColor = 0xFF0B1220,
    device = "spec:width=393dp,height=900dp,dpi=440",
)
@Composable
private fun TaskDetailPreview_New() {
    AutoControlTheme {
        TaskDetailContent(
            state = TaskDetailState(
                name = "任务 2",
                isNew = true,
                loaded = true,
            ),
        )
    }
}
