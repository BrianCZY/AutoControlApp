package com.example.autocontrol.data

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * 一条灰度任务。
 *
 * 为什么需要「任务」这一层：旧版只有一个全局时段，想再加一个「午休也变灰」
 * 就必须删掉原有的。改为任务列表后可以并存多条，各自独立增删、独立开关、
 * 独立选择生效星期，并有自己的名字。
 *
 * @property id 稳定的任务标识。**不可复用**——用于派生 AlarmManager 的 requestCode，
 *              若删除后立刻复用同一个 id，旧闹钟可能被新任务「继承」而提前触发。
 * @property name 用户可编辑的任务名，如「夜间护眼」「午休」。允许为空，
 *               展示时由 UI 兜底为「未命名任务」。
 * @property start 起始时间（含）
 * @property end   结束时间（不含）。允许 [start] > [end] 表示跨午夜
 *                （如 22:00 ~ 07:00），这是最常用的形态。
 * @property enabled 该任务是否生效。这是**唯一**的开关——不再有全局总开关，
 *                避免「总开关关着但任务开着」这种需要用户推理的双轨状态。
 * @property days 生效星期的位掩码，见 [ALL_DAYS] / [bitOf]。
 *                为空（0）表示不生效，UI 上应阻止这种状态被保存。
 */
data class GrayscaleTask(
    val id: Int,
    val name: String = "",
    val start: LocalTime,
    val end: LocalTime,
    val enabled: Boolean = true,
    val days: Int = ALL_DAYS,
) {
    /** 是否跨午夜（开始时间晚于结束时间） */
    val crossesMidnight: Boolean get() = start.isAfter(end)

    /** 是否全天生效（起止相同） */
    val isAllDay: Boolean get() = start == end

    /** 是否每天生效 */
    val isEveryDay: Boolean get() = days == ALL_DAYS

    /** 选中的天数 */
    val selectedDayCount: Int get() = Integer.bitCount(days and ALL_DAYS)

    fun isEnabledOn(day: DayOfWeek): Boolean = (days and bitOf(day)) != 0

    /**
     * 在指定时刻，本任务是否「正在生效」。
     *
     * 这是全项目唯一的时间判定入口——判定显示与否、计算下一次闹钟都走它，
     * 避免两处各写一套导致「到点不变灰」这类不一致。
     *
     * ### 跨午夜时星期的归属
     * 形如「周一 22:00 ~ 07:00」的任务，周二凌晨 02:00 这一段**属于周一**。
     * 因此凌晨段（`t < end`）要检查**前一天**是否在 [days] 里；
     * 若按当天判断，「仅周一」的任务下周二凌晨会错误地不生效。
     */
    fun isActiveAt(at: LocalDateTime): Boolean {
        if (!enabled) return false
        val t = at.toLocalTime()

        if (!crossesMidnight) {
            if (!isEnabledOn(at.dayOfWeek)) return false
            return if (isAllDay) true else !t.isBefore(start) && t.isBefore(end)
        }

        // 跨午夜：当天开始段判当天，凌晨结束段判前一天
        return when {
            !t.isBefore(start) -> isEnabledOn(at.dayOfWeek)
            t.isBefore(end) -> isEnabledOn(at.minusDays(1).dayOfWeek)
            else -> false
        }
    }

    /**
     * 某个「闹钟触发时刻」所属的生效日。
     *
     * 用于调度：跨午夜任务的结束闹钟落在次日凌晨，但它的生效日是前一天。
     * 例如「仅周一 22:00~07:00」的任务，周二 07:00 的结束闹钟必须按周一判断，
     * 否则会因为「周二不在选中列表」而永远排不上，遮罩就再也收不起来。
     */
    fun effectiveDateOf(triggerAt: LocalDateTime, isEnd: Boolean): LocalDateTime {
        val needsPrevDay = isEnd && crossesMidnight && triggerAt.toLocalTime().isBefore(start)
        return if (needsPrevDay) triggerAt.minusDays(1) else triggerAt
    }

    companion object {
        /** 任务数量上限。与 Scheduler 的 requestCode 区间、取消循环范围一致。 */
        const val MAX_TASKS = 16

        /** 周一 .. 周日 全选 */
        const val ALL_DAYS = 0b111_1111

        /** 单日对应的位。周一的位为最低位，便于用位运算表达「工作日」等组合。 */
        fun bitOf(day: DayOfWeek): Int = 1 shl (day.value - 1)

        /** 工作日常用组合，供 UI 快捷选择 */
        const val WEEKDAYS = 0b001_1111

        /** 周末组合 */
        const val WEEKEND = 0b110_0000

        /** 新建任务时的默认时间：22:00 ~ 07:00（跨午夜，最常见的护眼场景） */
        val DEFAULT_START: LocalTime = LocalTime.of(22, 0)
        val DEFAULT_END: LocalTime = LocalTime.of(7, 0)
    }
}
