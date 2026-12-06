package com.example.autocontrol.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.example.autocontrol.data.ControlState
import com.example.autocontrol.data.GrayscaleTask
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * AlarmManager 调度封装。负责为三类定时任务注册/取消精确闹钟。
 * 闹钟触发后通过显式 Intent 发给 [AutoControlService]（带 action 区分）。
 */
object Scheduler {

    private const val TAG = "Scheduler"

    // 广播 action（发给 AutoControlService）
    const val ACTION_SHUTDOWN = "com.example.autocontrol.action.SHUTDOWN"
    const val ACTION_GRAYSCALE_ON = "com.example.autocontrol.action.GRAYSCALE_ON"
    const val ACTION_GRAYSCALE_OFF = "com.example.autocontrol.action.GRAYSCALE_OFF"
    const val ACTION_NETWORK_ON = "com.example.autocontrol.action.NETWORK_ON"
    const val ACTION_NETWORK_OFF = "com.example.autocontrol.action.NETWORK_OFF"

    private const val REQUEST_SHUTDOWN = 2001
    private const val REQUEST_NETWORK_ON = 2004
    private const val REQUEST_NETWORK_OFF = 2005

    /**
     * 灰度闹钟的 requestCode 基址。
     *
     * 每个任务占两个号：`BASE + id*2` 为开始、`BASE + id*2 + 1` 为结束。
     * 用 id 派生而非列表下标——下标会随删除而漂移，导致旧闹钟被新任务「继承」。
     */
    private const val REQUEST_GRAYSCALE_BASE = 2100

    fun rescheduleAll(context: Context, state: ControlState) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        // 关机
        if (state.shutdownEnabled) {
            schedule(context, am, ACTION_SHUTDOWN, state.shutdownTime, REQUEST_SHUTDOWN)
        } else {
            cancel(context, am, ACTION_SHUTDOWN, REQUEST_SHUTDOWN)
        }

        // 灰度：先无条件清掉 id 区间内所有可能残留的闹钟，再按当前列表重排。
        // 「先全清再排」是必要的——任务被删除后，其 id 已不在列表里，
        // 只遍历现存任务无法得知该取消哪些号，残留的闹钟会在错误时间触发。
        cancelAllGrayscaleAlarms(context, am)
        if (state.grayscaleEnabled) {
            state.grayscaleTasks.filter { it.enabled }.forEach { task ->
                scheduleTaskEdge(
                    context, am, ACTION_GRAYSCALE_ON, task,
                    requestCode = REQUEST_GRAYSCALE_BASE + task.id * 2,
                    isEnd = false,
                )
                scheduleTaskEdge(
                    context, am, ACTION_GRAYSCALE_OFF, task,
                    requestCode = REQUEST_GRAYSCALE_BASE + task.id * 2 + 1,
                    isEnd = true,
                )
            }
        }

        // 断网
        if (state.networkEnabled) {
            schedule(context, am, ACTION_NETWORK_OFF, state.networkStart, REQUEST_NETWORK_OFF)
            schedule(context, am, ACTION_NETWORK_ON, state.networkEnd, REQUEST_NETWORK_ON)
        } else {
            cancel(context, am, ACTION_NETWORK_OFF, REQUEST_NETWORK_OFF)
            cancel(context, am, ACTION_NETWORK_ON, REQUEST_NETWORK_ON)
        }
    }

    fun cancelAll(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        cancel(context, am, ACTION_SHUTDOWN, REQUEST_SHUTDOWN)
        cancelAllGrayscaleAlarms(context, am)
        cancel(context, am, ACTION_NETWORK_ON, REQUEST_NETWORK_ON)
        cancel(context, am, ACTION_NETWORK_OFF, REQUEST_NETWORK_OFF)
    }

    /** 清掉 id 1..[GrayscaleTask.MAX_TASKS] 范围内所有灰度闹钟（含已删除任务的残留） */
    private fun cancelAllGrayscaleAlarms(context: Context, am: AlarmManager) {
        for (id in 1..GrayscaleTask.MAX_TASKS) {
            cancel(context, am, ACTION_GRAYSCALE_ON, REQUEST_GRAYSCALE_BASE + id * 2)
            cancel(context, am, ACTION_GRAYSCALE_OFF, REQUEST_GRAYSCALE_BASE + id * 2 + 1)
        }
    }

    /**
     * 为任务的一个边界（开始或结束）排下一次闹钟。
     *
     * 与单次 [schedule] 的区别：这里要跳过「星期不匹配」的日期。
     * 例如「仅周一 22:00~07:00」的任务，不能在周二排闹钟。
     */
    private fun scheduleTaskEdge(
        context: Context,
        am: AlarmManager,
        action: String,
        task: GrayscaleTask,
        requestCode: Int,
        isEnd: Boolean,
    ) {
        val triggerAt = nextEdgeMillis(task, isEnd)
        if (triggerAt == null) {
            // 未来 8 天内都排不上（例如一天都没选），清掉旧闹钟避免残留误触发
            Log.w(TAG, "任务 ${task.id} 的未来 8 天内没有可触发的边界点，跳过排程")
            cancel(context, am, action, requestCode)
            return
        }
        scheduleAt(context, am, action, triggerAt, requestCode)
    }

    private fun schedule(
        context: Context,
        am: AlarmManager,
        action: String,
        time: LocalTime,
        requestCode: Int,
    ) {
        scheduleAt(context, am, action, nextTriggerMillis(time), requestCode)
    }

    private fun scheduleAt(
        context: Context,
        am: AlarmManager,
        action: String,
        triggerAt: Long,
        requestCode: Int,
    ) {
        val pi = pendingIntent(context, action, requestCode)

        // Android 12+ 必须显式授予 SCHEDULE_EXACT_ALARM，否则 setExact 会抛 SecurityException，
        // 闹钟根本排不上（到点不触发）。这里显式检测并打出明确日志，避免“静默失败”难以排查。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            am.canScheduleExactAlarms() != true
        ) {
            Log.e(
                TAG,
                "精确闹钟权限(SCHEDULE_EXACT_ALARM)未授予，无法排程 $action，" +
                    "请前往 设置→应用→${context.packageName}→闹钟与提醒 授予，否则定时任务不会触发"
            )
            return
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                @Suppress("DEPRECATION")
                am.setExact(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
        } catch (e: SecurityException) {
            // 兜底：理论不会走到这里（上面已预检），仍打日志便于排查
            Log.e(TAG, "setExact 失败：${e.message}（action=$action）", e)
        }
    }

    private fun cancel(
        context: Context,
        am: AlarmManager,
        action: String,
        requestCode: Int,
    ) {
        val pi = pendingIntent(context, action, requestCode)
        am.cancel(pi)
    }

    /**
     * 闹钟的 PendingIntent 指向 **广播接收器** 而非 Service。
     *
     * 关键原因：PendingIntent.getService 在进程已被杀掉时，需要在后台拉起前台服务，
     * Android 12+ 会抛 ForegroundServiceStartNotAllowedException —— 到点就静默失联，
     * 表现为"有时候生效有时候不生效"。
     * 广播接收器是 manifest 静态注册的，进程不在也能被拉起，这条路径必然可达。
     */
    private fun pendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, AlarmActionReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** 计算下一次到达 [time] 的毫秒时间戳（如果今天已过，则明天）。 */
    private fun nextTriggerMillis(time: LocalTime): Long {
        val now = ZonedDateTime.now()
        var target = now.withHour(time.hour).withMinute(time.minute).withSecond(0).withNano(0)
        if (!target.isAfter(now)) {
            target = target.plusDays(1)
        }
        return target.toInstant().toEpochMilli()
    }

    /**
     * 计算任务某个边界下一次触发的毫秒时间戳，找不到返回 null。
     *
     * 逐日试探 0..7 天：只要候选时刻晚于现在、且它所属的**生效日**
     * 在任务的星期列表里，就是答案。
     *
     * ### 为什么结束边界要用「生效日」而不是「候选日」
     * 跨午夜任务的结束时刻落在次日凌晨。对「仅周一 22:00~07:00」而言，
     * 周二 07:00 这个结束闹钟的生效日是**周一**。若直接看候选日的星期，
     * 会因为「周二不在选中列表」而永远排不上 —— 遮罩就再也收不起来了。
     * [GrayscaleTask.effectiveDateOf] 专门处理这一偏移。
     */
    private fun nextEdgeMillis(task: GrayscaleTask, isEnd: Boolean): Long? {
        val now = ZonedDateTime.now()
        val target = if (isEnd) task.end else task.start
        // 0..7 覆盖「今天」到「整整一周后」，足以命中任意星期组合
        for (offset in 0L..7L) {
            val candidate = now.toLocalDate().plusDays(offset)
                .atTime(target)
                .atZone(now.zone)
            if (!candidate.isAfter(now)) continue
            val effective = task.effectiveDateOf(candidate.toLocalDateTime(), isEnd)
            if (task.isEnabledOn(effective.dayOfWeek)) {
                return candidate.toInstant().toEpochMilli()
            }
        }
        return null
    }
}
