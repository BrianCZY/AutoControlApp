package com.example.autocontrol.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import com.example.autocontrol.AutoControlApplication
import com.example.autocontrol.data.ControlState

/**
 * 灰度遮罩的无障碍服务。
 *
 * 为什么用无障碍浮窗（TYPE_ACCESSIBILITY_OVERLAY）而不是普通悬浮窗：
 * HarmonyOS 4.2 / Android 12+ 引入 BLOCK_UNTRUSTED_TOUCHES，普通 TYPE_APPLICATION_OVERLAY
 * 浮窗的触摸会被系统拦截，无法穿透到其他应用（表现为“本应用能点、其他应用点不动”）。
 * 而 TYPE_ACCESSIBILITY_OVERLAY 属于“可信窗口”，触摸穿透不受该限制——这正是屏幕滤镜 /
 * 护眼类应用在 Android 12+ 的标准做法。代价：需用户在系统设置里开启本应用的无障碍服务
 * （App 内跳转，无需连接电脑）。
 *
 * 注：Play 策略检查会提示 AccessibilityService 的使用需符合政策（需在 Play 控制台完成无障碍声明）。
 * 本应用用作"屏幕灰度滤镜/护眼"，不读取任何窗口内容、不绕过隐私控制，故按 id 抑制该提示。
 */
@Suppress("AccessibilityPolicy")
class GrayscaleAccessibilityService : AccessibilityService() {

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null

    /** 广播是否已注册：onServiceConnected 可能被多次回调，避免重复注册 */
    private var receiverRegistered = false

    /** 权限指引浮窗（小卡片，位于系统设置页之上，可点击关闭，不遮挡全屏操作） */
    private var guideView: View? = null

    private val commandReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            // 广播回调里抛异常会让整个进程崩溃（进而被系统连带关闭无障碍服务），
            // 因此每个动作都独立兜异常，保证任何一条指令失败都不影响服务存活。
            runCatching {
                when (intent?.action) {
                    ACTION_SHOW -> showOverlay()
                    ACTION_HIDE -> removeOverlay()
                    ACTION_GUIDE_SHOW -> showGuideOverlay(
                        title = intent.getStringExtra(EXTRA_GUIDE_TITLE).orEmpty(),
                        steps = intent.getStringExtra(EXTRA_GUIDE_STEPS).orEmpty(),
                        dismissText = intent.getStringExtra(EXTRA_GUIDE_DISMISS).orEmpty(),
                    )
                    ACTION_GUIDE_HIDE -> removeGuideOverlay()
                    ACTION_REFRESH_STYLE -> applyOverlayStyle(
                        color = intent.getIntExtra(EXTRA_STYLE_COLOR, -1),
                        alpha = intent.getIntExtra(EXTRA_STYLE_ALPHA, -1),
                    )
                }
            }.onFailure { Log.e(TAG, "处理指令失败：${intent?.action}", it) }
        }
    }

    companion object {
        private const val TAG = "GrayscaleA11y"
        private const val CHANNEL = "com.example.autocontrol.GRAYSCALE"
        const val ACTION_SHOW = "$CHANNEL.SHOW"
        const val ACTION_HIDE = "$CHANNEL.HIDE"
        const val ACTION_GUIDE_SHOW = "$CHANNEL.GUIDE_SHOW"
        const val ACTION_GUIDE_HIDE = "$CHANNEL.GUIDE_HIDE"
        const val ACTION_REFRESH_STYLE = "$CHANNEL.REFRESH_STYLE"

        const val EXTRA_GUIDE_TITLE = "guide_title"
        const val EXTRA_GUIDE_STEPS = "guide_steps"
        const val EXTRA_GUIDE_DISMISS = "guide_dismiss"

        const val EXTRA_STYLE_COLOR = "style_color"
        const val EXTRA_STYLE_ALPHA = "style_alpha"

        /**
         * 灰罩当前是否真的挂在屏幕上。
         *
         * 供 [AutoControlService] 的监测循环读取，用于「实际状态 vs 期望状态」比对，
         * 从而实现自愈：若灰罩被意外移除（无障碍重连、窗口被系统清掉），
         * 下一轮监测发现不一致就会重新挂上，不必等下一次任务切换。
         */
        @Volatile
        var overlayShowing: Boolean = false
            private set

        /**
         * 无障碍服务是否已开启。
         *
         * 双重校验，避免被 ROM 的存储格式差异误导成「未开启」——
         * 之前只解析 ENABLED_ACCESSIBILITY_SERVICES 并硬比较全类名，
         * 而部分 ROM（含 HarmonyOS）会存成短名 `pkg/.service.Xxx`，导致明明开着却判定为关闭，
         * 表现为「每次启动 App 都要求重新申请」。
         *
         * 1) 首选 AccessibilityManager：官方接口，能拿到真实解析后的组件信息；
         * 2) 兜底解析 Secure 字符串：兼容短名与全类名两种写法。
         */
        fun isEnabled(context: Context): Boolean {
            val target = ComponentName(context, GrayscaleAccessibilityService::class.java)

            // 1) AccessibilityManager
            val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            if (am != null) {
                val enabled = runCatching {
                    am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                }.getOrDefault(emptyList())
                for (info in enabled) {
                    val si = info?.resolveInfo?.serviceInfo ?: continue
                    if (si.packageName == target.packageName &&
                        normalizeClassName(si.packageName, si.name) == target.className
                    ) {
                        return true
                    }
                }
            }

            // 2) Secure 字符串兜底（部分 ROM 上 AM 列表在服务刚启用时为空）
            val raw = runCatching {
                Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                )
            }.getOrNull() ?: return false

            return raw.split(':').any { entry ->
                val cn = ComponentName.unflattenFromString(entry) ?: return@any false
                cn.packageName == target.packageName &&
                    normalizeClassName(cn.packageName, cn.className) == target.className
            }.also { matched ->
                if (!matched) {
                    // 判定为「未开启」时打出原始登记串：若这里其实包含本服务，
                    // 说明是 ROM 的格式差异导致误判（排查「每次启动都要重新申请」的关键线索）。
                    Log.w(TAG, "无障碍服务判定为未开启。目标=${target.flattenToString()} 登记串=$raw")
                }
            }
        }

        /** 把短类名 `.service.Xxx` 展开成全类名，便于统一比较 */
        private fun normalizeClassName(packageName: String, className: String): String =
            if (className.startsWith(".")) packageName + className else className

        /** 打开无障碍设置页，引导用户开启本应用的无障碍服务（App 内跳转，无需电脑） */
        fun openSettings(context: Context) {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }

        /** 请求显示灰罩（仅当无障碍服务已启用时生效） */
        fun show(context: Context) {
            context.sendBroadcast(Intent(ACTION_SHOW).setPackage(context.packageName))
        }

        /** 请求移除灰罩 */
        fun hide(context: Context) {
            context.sendBroadcast(Intent(ACTION_HIDE).setPackage(context.packageName))
        }

        /**
         * 在系统设置页之上显示“权限指引”浮窗。
         * 指引卡片尺寸较小、可点击关闭，只占屏幕底部一条区域，不影响用户操作其余界面。
         * 仅在无障碍服务已开启时有效（服务未开启时无窗口可依附）。
         */
        fun showGuide(context: Context, title: String, steps: String, dismissText: String) {
            val intent = Intent(ACTION_GUIDE_SHOW).apply {
                setPackage(context.packageName)
                putExtra(EXTRA_GUIDE_TITLE, title)
                putExtra(EXTRA_GUIDE_STEPS, steps)
                putExtra(EXTRA_GUIDE_DISMISS, dismissText)
            }
            context.sendBroadcast(intent)
        }

        /** 移除权限指引浮窗（例如用户已回到本应用） */
        fun hideGuide(context: Context) {
            context.sendBroadcast(Intent(ACTION_GUIDE_HIDE).setPackage(context.packageName))
        }

        /**
         * 通知正在显示的灰罩按最新配置重绘（颜色/浓度改动后调用）。
         * 颜色与浓度直接随广播携带，避免读取 DataStore 的异步滞后导致重绘成旧值。
         * 未显示灰罩时该广播无副作用。
         */
        fun refreshStyle(context: Context, rgb: Int, alpha: Int) {
            val intent = Intent(ACTION_REFRESH_STYLE).apply {
                setPackage(context.packageName)
                putExtra(EXTRA_STYLE_COLOR, rgb and 0xFFFFFF)
                putExtra(EXTRA_STYLE_ALPHA, alpha)
            }
            context.sendBroadcast(intent)
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    override fun onServiceConnected() {
        super.onServiceConnected()
        A11yDiagnostics.onConnected(this)

        // 运行时再收紧一次服务配置（双保险）：
        // 有些 ROM 会忽略 XML 里的事件类型，或沿用上次缓存的配置。
        // 本服务只画遮罩、不需要任何界面信息，因此把事件压到最小、节流放到最大，
        // 避免高频回调被系统判定为异常而无故关闭无障碍服务。
        runCatching {
            serviceInfo = (serviceInfo ?: AccessibilityServiceInfo()).apply {
                eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
                notificationTimeout = 1000L
            }
        }.onFailure { Log.e(TAG, "收紧无障碍服务配置失败", it) }

        // 初始化全过程包 try/catch：无障碍服务一旦抛异常，系统可能直接把它标记为异常并关闭，
        // 表现就是「每次回到 App 都要重新开启无障碍」。
        runCatching {
            windowManager = getSystemService(WINDOW_SERVICE) as? WindowManager
            if (!receiverRegistered) {
                val filter = IntentFilter().apply {
                    addAction(ACTION_SHOW)
                    addAction(ACTION_HIDE)
                    addAction(ACTION_GUIDE_SHOW)
                    addAction(ACTION_GUIDE_HIDE)
                    addAction(ACTION_REFRESH_STYLE)
                }
                // 广播仅应用内部收发，显式声明 NOT_EXPORTED；Android 13 以下走旧重载。
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    registerReceiver(commandReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    registerReceiver(commandReceiver, filter)
                }
                receiverRegistered = true
            }
        }.onFailure { Log.e(TAG, "无障碍服务初始化失败", it) }

        // 服务被启用/重连时按「任务的开关 + 当前时间」决定是否显示：
        // 只有在任务时间区间内才出灰罩，避免一启用就整屏变灰。
        runCatching {
            val state = (application as? AutoControlApplication)
                ?.settingsRepository?.state?.value
            if (state != null && GrayscaleSchedule.shouldShow(state)) {
                showOverlay()
            } else {
                removeOverlay()
            }
        }.onFailure { Log.e(TAG, "恢复灰罩状态失败", it) }

        // 保活锚点：无障碍服务由系统绑定、进程优先级高、被回收后会自动重连。
        // 借每次连接（首次开启 / 重连）把心跳链重新点火，让保活多一条不依赖前台服务的入口。
        // 必须兜异常：无障碍服务抛异常可能被系统直接关闭（表现为"每次回 App 都要重开"）。
        runCatching {
            ServiceKeeper.anchorKick(this)
        }.onFailure { Log.e(TAG, "保活锚点点火失败", it) }
    }

    /** 系统解绑（用户在设置里关闭、或服务被系统回收）时清理窗口与监听，避免残留 */
    override fun onUnbind(intent: Intent?): Boolean {
        A11yDiagnostics.onUnbind(this)
        cleanup()
        return super.onUnbind(intent)
    }

    private fun cleanup() {
        if (receiverRegistered) {
            runCatching { unregisterReceiver(commandReceiver) }
            receiverRegistered = false
        }
        removeOverlay()
        removeGuideOverlay()
    }

    // 注意：不移除也不重写 onStartCommand。
    // 无障碍服务的生命周期完全由系统管理（不是通过 startService 启动的），
    // 之前返回 START_STICKY 属于误用，可能让系统按普通服务的方式反复重启它，
    // 反而增加被判定异常、进而自动关闭无障碍服务的概率。

    private fun showOverlay() {
        if (overlayView != null) return
        val wm = windowManager ?: return
        val view = FrameLayout(this).apply {
            setBackgroundColor(currentOverlayColor())
        }
        try {
            wm.addView(view, buildOverlayParams())
            overlayView = view
            overlayShowing = true
            Log.d(TAG, "灰罩已显示")
        } catch (e: Exception) {
            // 理论上无障碍浮窗不会失败；若失败仅移除，不影响其他功能
            Log.e(TAG, "灰罩添加失败", e)
            removeOverlay()
        }
    }

    /**
     * 构造覆盖整块屏幕（含状态栏 / 导航栏 / 刘海）的窗口参数。
     *
     * 只写 MATCH_PARENT 是**不够**的，默认窗口会被系统栏"避开"：
     * 结果就是顶部状态栏和底部导航栏留下两条未染色的白边。
     * 要真正铺满需要同时满足以下条件：
     *
     * 1. `FLAG_LAYOUT_IN_SCREEN`：按整个屏幕布局，而不是按"可用区域"；
     * 2. `FLAG_LAYOUT_NO_LIMITS`：允许超出屏幕边界，这是能盖住状态栏的关键；
     * 3. `layoutInDisplayCutoutMode = ALWAYS/SHORT_EDGES`：延伸到刘海/挖孔区域，
     *    否则异形屏顶部会残留一块未覆盖的"缺口"；
     * 4. `setFitInsetsTypes(0)`：不避让任何系统栏 insets（API 30+ 若不设置，
     *    窗口仍会被 insets 裁掉，前三条都白做）。
     *
     * 窗口类型保持 TYPE_ACCESSIBILITY_OVERLAY（层级 2032），
     * 高于 TYPE_STATUS_BAR（2000）与 TYPE_NAVIGATION_BAR（2019），
     * 因此无需额外提权即可盖在系统栏之上。
     */
    private fun buildOverlayParams(): WindowManager.LayoutParams {
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START

            // 3) 刘海 / 挖孔区域
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        // ALWAYS：短边与长边都延伸进 cutout，异形屏可完整覆盖
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    } else {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
            }

            // 4) 不避让系统栏 insets（0 = WindowInsets.Type.none()）
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setFitInsetsTypes(0)
            }
        }
    }

    private fun removeOverlay() {
        overlayView?.let {
            runCatching { windowManager?.removeView(it) }
        }
        overlayView = null
        overlayShowing = false
    }

    /** 按当前配置（颜色 + 浓度）算出灰罩的实际 ARGB */
    private fun currentOverlayColor(): Int {
        val state = (application as? AutoControlApplication)?.settingsRepository?.state?.value
            ?: return Color.argb(
                ControlState.DEFAULT_GRAYSCALE_ALPHA,
                0x80, 0x80, 0x80,
            )
        val rgb = state.grayscaleColor and 0xFFFFFF
        return Color.argb(
            state.grayscaleAlpha,
            (rgb shr 16) and 0xFF,
            (rgb shr 8) and 0xFF,
            rgb and 0xFF,
        )
    }

    /**
     * 用广播带来的颜色/浓度重绘正在显示的灰罩。
     * 参数为 -1 时（理论上不会发生）退回读取当前配置。
     */
    private fun applyOverlayStyle(color: Int, alpha: Int) {
        val view = overlayView as? FrameLayout ?: return
        if (color < 0 || alpha < 0) {
            view.setBackgroundColor(currentOverlayColor())
            return
        }
        view.setBackgroundColor(
            Color.argb(
                alpha.coerceIn(ControlState.MIN_GRAYSCALE_ALPHA, ControlState.MAX_GRAYSCALE_ALPHA),
                (color shr 16) and 0xFF,
                (color shr 8) and 0xFF,
                color and 0xFF,
            )
        )
    }

    /**
     * 绘制“权限指引”小卡片浮窗。
     *
     * 与灰罩不同，指引卡片需要可点击（“知道了”按钮），因此不带 FLAG_NOT_TOUCHABLE；
     * 但窗口尺寸只占屏幕底部一条（宽度=屏宽-32dp、高度包裹内容），
     * 其余区域的触摸仍会正常落到系统设置页上，不会影响用户操作。
     */
    private fun showGuideOverlay(title: String, steps: String, dismissText: String) {
        val wm = windowManager ?: return
        removeGuideOverlay()
        if (title.isBlank()) return

        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val card = GuideCard.create(
            context = this,
            title = title,
            steps = steps,
            dismissText = dismissText,
            onDismiss = { removeGuideOverlay() },
        )

        val screenWidth = resources.displayMetrics.widthPixels
        val params = WindowManager.LayoutParams(
            (screenWidth - dp(32)).coerceAtLeast(dp(220)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // 可点击但不抢焦点：不弹输入法、不影响系统页面的正常交互
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            // 抬离底部手势区，避免遮挡系统导航
            y = dp(88)
        }
        try {
            wm.addView(card, params)
            guideView = card
        } catch (_: Exception) {
            removeGuideOverlay()
        }
    }

    private fun removeGuideOverlay() {
        guideView?.let { view -> runCatching { windowManager?.removeView(view) } }
        guideView = null
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) {
        // 本服务仅用于绘制灰罩，不处理无障碍事件
    }

    override fun onInterrupt() {
        // 无需处理
    }

    override fun onDestroy() {
        A11yDiagnostics.onDestroy(this)
        cleanup()
        super.onDestroy()
    }
}
