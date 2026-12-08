package com.example.autocontrol.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.LocalTime

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "auto_control_prefs")

object PrefKeys {
    val ShutdownEnabled = booleanPreferencesKey("shutdown_enabled")
    val ShutdownTime = stringPreferencesKey("shutdown_time") // "HH:mm"

    /** @deprecated 总开关已移除，任务自身的 enabled 即唯一开关。仅为兼容旧数据保留 key。 */
    val GrayscaleEnabled = booleanPreferencesKey("grayscale_enabled")

    /** 灰度任务列表，格式见 [SettingsRepository.encodeTasks] */
    val GrayscaleTasks = stringPreferencesKey("grayscale_tasks")

    // ---- 旧版单时段字段，仅用于迁移，不再写入 ----
    val GrayscaleStart = stringPreferencesKey("grayscale_start") // "HH:mm"
    val GrayscaleEnd = stringPreferencesKey("grayscale_end")

    val GrayscaleColor = intPreferencesKey("grayscale_color") // 0xRRGGBB
    val GrayscaleAlpha = intPreferencesKey("grayscale_alpha") // 0..255
    val NetworkEnabled = booleanPreferencesKey("network_enabled")
    val NetworkStart = stringPreferencesKey("network_start")
    val NetworkEnd = stringPreferencesKey("network_end")
    val HideFromRecents = booleanPreferencesKey("hide_from_recents")
}

/**
 * DataStore 仓库，封装"控制设置"的持久化与读取。
 * 对外暴露 [state] (StateFlow) 和若干 suspend 写入方法。
 * 使用 StateFlow（而非冷 Flow）是为了让非协程场景（如无障碍服务 onServiceConnected）
 * 能直接读取最新的灰度开关状态。
 */
class SettingsRepository(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val state: StateFlow<ControlState> = context.dataStore.data.map { it.toControlState() }
        .stateIn(scope, SharingStarted.Eagerly, ControlState())

    /**
     * 直接读一次磁盘上的最新值，绕过 [state] 的 StateFlow 缓存。
     *
     * 为什么需要：写完（`edit` 返回）后紧接着要按新配置重排闹钟，
     * 而 [state] 是 `stateIn` 出来的，上游收集与下游读之间存在异步窗口，
     * 此刻 `state.first()` 有可能拿到**写入前**的旧值 —— 表现就是
     * 「时间已经改了，但闹钟还排在旧时间上」。
     * DataStore 保证 `edit` 返回后 `data` 的首个值即最新值，直接读它才可靠。
     */
    suspend fun readFresh(): ControlState = context.dataStore.data.first().toControlState()

    private fun Preferences.toControlState(): ControlState = ControlState(
        shutdownEnabled = this[PrefKeys.ShutdownEnabled] ?: false,
        shutdownTime = this[PrefKeys.ShutdownTime]?.toLocalTimeOrNull() ?: LocalTime.of(23, 0),
        grayscaleTasks = readTasks(this),
        grayscaleColor = this[PrefKeys.GrayscaleColor] ?: ControlState.DEFAULT_GRAYSCALE_COLOR,
        grayscaleAlpha = this[PrefKeys.GrayscaleAlpha] ?: ControlState.DEFAULT_GRAYSCALE_ALPHA,
        networkEnabled = this[PrefKeys.NetworkEnabled] ?: false,
        networkStart = this[PrefKeys.NetworkStart]?.toLocalTimeOrNull() ?: LocalTime.of(23, 0),
        networkEnd = this[PrefKeys.NetworkEnd]?.toLocalTimeOrNull() ?: LocalTime.of(7, 0),
        // 默认隐藏：本应用为后台常驻型，不需要留在最近任务里
        hideFromRecents = this[PrefKeys.HideFromRecents] ?: true,
    )

    /**
     * 读取任务列表，并处理「从未写过新 key」的迁移。
     *
     * 关键点：用 `contains` 而不是「解析结果为空就回退」来区分「空列表」与「未初始化」。
     * 用户删光所有任务时存的是空字符串，若按空即回退，会凭空冒出一个默认任务。
     */
    private fun readTasks(prefs: Preferences): List<GrayscaleTask> {
        if (prefs.contains(PrefKeys.GrayscaleTasks)) {
            return decodeTasks(prefs[PrefKeys.GrayscaleTasks].orEmpty())
        }
        // 旧版只有单一 start/end，迁移成一条任务，保留用户原有配置
        val start = prefs[PrefKeys.GrayscaleStart]?.toLocalTimeOrNull()
            ?: GrayscaleTask.DEFAULT_START
        val end = prefs[PrefKeys.GrayscaleEnd]?.toLocalTimeOrNull()
            ?: GrayscaleTask.DEFAULT_END
        return listOf(
            GrayscaleTask(
                id = 1,
                // 迁移数据没有名字，给个可读的默认名而不是让 UI 显示「未命名任务」
                name = "夜间护眼",
                start = start,
                end = end,
            )
        )
    }

    suspend fun setShutdownEnabled(enabled: Boolean) {
        context.dataStore.edit { it[PrefKeys.ShutdownEnabled] = enabled }
    }

    suspend fun setShutdownTime(time: LocalTime) {
        context.dataStore.edit { it[PrefKeys.ShutdownTime] = time.toHhmm() }
    }

    /** 灰罩颜色（0xRRGGBB） */
    suspend fun setGrayscaleColor(rgb: Int) {
        context.dataStore.edit { it[PrefKeys.GrayscaleColor] = rgb and 0xFFFFFF }
    }

    /**
     * 新建一条灰度任务。
     *
     * @return 新任务 id；已达上限 [GrayscaleTask.MAX_TASKS] 或写入失败时返回 null。
     */
    suspend fun addGrayscaleTask(
        name: String,
        start: LocalTime,
        end: LocalTime,
        enabled: Boolean = true,
        days: Int = GrayscaleTask.ALL_DAYS,
    ): Int? {
        var createdId: Int? = null
        context.dataStore.edit { prefs ->
            val current = readTasks(prefs)
            if (current.size >= GrayscaleTask.MAX_TASKS) return@edit
            // 取最小的空闲 id：保持紧凑，且不会与已删除任务留下残留闹钟冲突
            val id = generateSequence(1) { it + 1 }
                .first { candidate -> current.none { it.id == candidate } }
            prefs[PrefKeys.GrayscaleTasks] = encodeTasks(
                current + GrayscaleTask(
                    id = id,
                    name = name,
                    start = start,
                    end = end,
                    enabled = enabled,
                    days = days,
                )
            )
            createdId = id
        }
        return createdId
    }

    /** 删除指定任务。id 之后不会复用，避免旧闹钟被「继承」。 */
    suspend fun deleteGrayscaleTask(id: Int) {
        context.dataStore.edit { prefs ->
            val current = readTasks(prefs)
            prefs[PrefKeys.GrayscaleTasks] = encodeTasks(current.filterNot { it.id == id })
        }
    }

    /** 整体替换指定任务（详情页改时间/开关/星期都走这里，一次写完整字段） */
    suspend fun updateGrayscaleTask(task: GrayscaleTask) {
        context.dataStore.edit { prefs ->
            val current = readTasks(prefs)
            prefs[PrefKeys.GrayscaleTasks] = encodeTasks(
                current.map { if (it.id == task.id) task else it }
            )
        }
    }

    /** 灰罩浓度（0..255） */
    suspend fun setGrayscaleAlpha(alpha: Int) {
        context.dataStore.edit {
            it[PrefKeys.GrayscaleAlpha] = alpha.coerceIn(
                ControlState.MIN_GRAYSCALE_ALPHA,
                ControlState.MAX_GRAYSCALE_ALPHA,
            )
        }
    }

    suspend fun setNetworkEnabled(enabled: Boolean) {
        context.dataStore.edit { it[PrefKeys.NetworkEnabled] = enabled }
    }

    suspend fun setNetworkStart(time: LocalTime) {
        context.dataStore.edit { it[PrefKeys.NetworkStart] = time.toHhmm() }
    }

    suspend fun setNetworkEnd(time: LocalTime) {
        context.dataStore.edit { it[PrefKeys.NetworkEnd] = time.toHhmm() }
    }

    /** 是否从最近任务列表隐藏本应用 */
    suspend fun setHideFromRecents(hidden: Boolean) {
        context.dataStore.edit { it[PrefKeys.HideFromRecents] = hidden }
    }

    private fun LocalTime.toHhmm(): String =
        "%02d:%02d".format(hour, minute)

    private fun String.toLocalTimeOrNull(): LocalTime? = runCatching {
        val (h, m) = split(":").map { it.toInt() }
        LocalTime.of(h, m)
    }.getOrNull()

    /**
     * 任务列表编码，条目之间用 `;` 分隔，字段用 `,` 分隔：
     * `id,HH:mm,HH:mm,enabled,days,name`
     *
     * ### 为什么名字要 URL-encode
     * 任务名是用户自由输入的，可能含 `,` 或 `;`（如「工作;学习」「午休,13点」）。
     * 直接拼进去会把一条记录切成两条，读取时静默丢数据。
     * `URLEncoder` 把分隔符转义成 %XX，解码后原样还原，是最省事且不会漏的办法。
     *
     * 空列表编码为 `""`，与「key 不存在」由 `contains` 区分。
     */
    private fun encodeTasks(tasks: List<GrayscaleTask>): String =
        tasks.joinToString(";") {
            "${it.id},${it.start.toHhmm()},${it.end.toHhmm()}," +
                "${if (it.enabled) 1 else 0},${it.days},${encodeName(it.name)}"
        }

    private fun encodeName(name: String): String =
        URLEncoder.encode(name, StandardCharsets.UTF_8.name())

    private fun decodeName(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        return runCatching { URLDecoder.decode(raw, StandardCharsets.UTF_8.name()) }
            .getOrDefault("")
    }

    /**
     * 解析任务列表。任何一条格式异常都单独丢弃，不影响其余条目。
     *
     * 兼容三代格式：
     * - 3 段：`id,HH:mm,HH:mm`            —— 最早版本，视为启用 + 每天
     * - 5 段：`id,HH:mm,HH:mm,enabled,days` —— 上一版本，无名字
     * - 6 段：追加 `name`（URL-encode）
     */
    private fun decodeTasks(raw: String): List<GrayscaleTask> {
        if (raw.isBlank()) return emptyList()
        return raw.split(";").mapNotNull { entry ->
            val parts = entry.split(",")
            if (parts.size < 3) return@mapNotNull null
            val id = parts[0].toIntOrNull() ?: return@mapNotNull null
            val start = parts[1].toLocalTimeOrNull() ?: return@mapNotNull null
            val end = parts[2].toLocalTimeOrNull() ?: return@mapNotNull null
            // id 必须落在 Scheduler 预留的区间内，否则会算出越界的 requestCode
            if (id < 1 || id > GrayscaleTask.MAX_TASKS) return@mapNotNull null

            // 缺省值对齐旧版语义：启用 + 每天
            val enabled = parts.getOrNull(3)?.let { it == "1" } ?: true
            // days 非法或为 0（一天都没选）时回退成每天，避免任务永远不生效
            val days = parts.getOrNull(4)?.toIntOrNull()
                ?.takeIf { it and GrayscaleTask.ALL_DAYS != 0 }
                ?: GrayscaleTask.ALL_DAYS

            GrayscaleTask(
                id = id,
                name = decodeName(parts.getOrNull(5)),
                start = start,
                end = end,
                enabled = enabled,
                days = days and GrayscaleTask.ALL_DAYS,
            )
        }.distinctBy { it.id }
    }
}
