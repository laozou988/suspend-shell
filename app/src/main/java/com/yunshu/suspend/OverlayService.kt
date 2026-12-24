package com.yunshu.suspend

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.yunshu.suspend.api.ContentApi
import com.yunshu.suspend.api.ContentData
import com.yunshu.suspend.api.ContentModule
import okhttp3.Call

/**
 * 悬浮屏服务：常驻任意应用上层。
 * - 悬浮球：常驻入口，可随心拖拽；首次点击 = 远程取数并弹出悬浮屏
 * - 悬浮屏：贴底底部抽屉，右上角「切换」图标承担四态循环：
 *   ① 贴底 1/4 → ② 展开 1/2 → ③ 折叠上半屏（下半屏空出）→ 收起（关屏回悬浮球）
 * - 复制：跟随内容，每条内容自带「复制」按钮（对齐小程序 result 页）
 * - 数据：首次点悬浮球取数，点收起断开远程取数，避免常挂阻塞
 */
class OverlayService : Service() {

    companion object {
        private const val CHANNEL_ID = "overlay_channel"
        private const val NOTIFY_ID = 1001
        private const val STATE_QUARTER = 0
        private const val STATE_HALF = 1
        private const val STATE_TOP = 2
        private const val STATE_MIN = 3

        var isRunning = false
            private set

        // 后端内容接口：悬浮屏最近一条产物（店铺编码 + 会员号双标识取数）
        var contentUrl = ContentApi.latestUrl
    }

    private var wm: WindowManager? = null
    private var capsuleView: View? = null
    private var panelView: View? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var tvPanelTitle: TextView? = null
    private var llContent: LinearLayout? = null
    private var state = STATE_QUARTER
    private var pendingCall: Call? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var panelToast: TextView? = null
    // 顶部四平台导航（与后台调试面板同款）
    private var llTabs: LinearLayout? = null
    private val tabViews = ArrayList<TabHolder>()
    private var activeTab = 0
    private var currentData: ContentData? = null
    private val TAB_LABELS = arrayOf("朋友圈", "小红书", "小绿书", "抖音快手")

    private data class TabHolder(val title: TextView, val indicator: View)
    private val hideToastRunnable = Runnable { panelToast?.visibility = View.GONE }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        createChannel()
        isRunning = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFY_ID, buildNotification())
        showCapsule()
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        pendingCall?.cancel()
        removeView(capsuleView)
        removeView(panelView)
        capsuleView = null
        panelView = null
        super.onDestroy()
    }

    private fun removeView(v: View?) {
        v?.let { runCatching { wm?.removeView(it) } }
    }

    private fun createChannel() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CHANNEL_ID, "悬浮屏", NotificationManager.IMPORTANCE_LOW)
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("智小策悬浮屏运行中")
            .setContentText("点按返回设置")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    // ===== 悬浮球（常驻、可随心拖拽）=====
    private fun showCapsule() {
        if (capsuleView != null) return
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_view, null)
        val size = (65 * resources.displayMetrics.density).toInt()   // 窗口显式固定为正方形，保证圆形
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 500
        }
        wm?.addView(view, params)
        capsuleView = view
        bindDrag(view, params)
        // 悬浮球点击：未展开=展开悬浮屏（自动取数）；已展开=收起悬浮屏（断取数）
        view.setOnClickListener {
            // 未登录（无身份绑定）不放行悬浮屏，提示先回应用登录
            if (!IdentityStore.isLoggedIn(this)) {
                toast("请先打开应用登录")
                return@setOnClickListener
            }
            if (panelView == null) showPanel() else hidePanel()
        }
    }

    // ===== 悬浮屏（贴底底部抽屉，四态循环）=====
    private fun showPanel() {
        if (panelView != null) return
        state = STATE_QUARTER
        val dm: DisplayMetrics = resources.displayMetrics
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_panel, null)
        val params = WindowManager.LayoutParams(
            (dm.widthPixels * 0.92).toInt(),
            (dm.heightPixels / 4).toInt(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            x = 0
            y = 0
        }
        wm?.addView(view, params)
        panelView = view
        panelParams = params
        view.setBackgroundResource(R.drawable.bg_panel_bottom)

        tvPanelTitle = view.findViewById(R.id.tvPanelTitle)
        llContent = view.findViewById(R.id.llContent)
        llTabs = view.findViewById(R.id.llTabs)
        setupTabs()
        view.findViewById<ImageView>(R.id.btnToggle).setOnClickListener { toggleState() }
        view.findViewById<LinearLayout>(R.id.titleBar).let { bindTitleDrag(it) }

        loadContent()
    }

    private fun toggleState() {
        when (state) {
            STATE_QUARTER -> applyState(STATE_HALF)
            STATE_HALF -> applyState(STATE_TOP)
            STATE_TOP -> applyState(STATE_MIN)
            STATE_MIN -> applyState(STATE_QUARTER)
            else -> applyState(STATE_QUARTER)
        }
    }

    private fun applyState(next: Int) {
        state = next
        val dm: DisplayMetrics = resources.displayMetrics
        val params = panelParams ?: return
        val view = panelView ?: return
        val prevGravity = params.gravity
        val prevY = params.y
        params.width = (dm.widthPixels * 0.92).toInt()
        params.x = 0
        params.y = 0
        when (next) {
            STATE_QUARTER -> {
                params.height = dm.heightPixels / 4
                params.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                view.setBackgroundResource(R.drawable.bg_panel_bottom)
            }
            STATE_HALF -> {
                params.height = dm.heightPixels / 2
                params.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                view.setBackgroundResource(R.drawable.bg_panel_bottom)
            }
            STATE_TOP -> {
                params.height = dm.heightPixels / 4
                params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                params.y = dm.heightPixels / 2   // 上边缘锚定中线不动，收起下半部分，露出屏幕底部
                view.setBackgroundResource(R.drawable.bg_panel)
            }
            STATE_MIN -> {
                // 基于③原位收起内容框：保持切换前的停靠位置，仅展示标题栏一条
                params.height = (resources.displayMetrics.density * 52).toInt()
                params.gravity = prevGravity
                params.y = prevY
                view.setBackgroundResource(R.drawable.bg_panel)
            }
        }
        runCatching { wm?.updateViewLayout(view, params) }
    }

    private fun hidePanel() {
        pendingCall?.cancel()   // 收起 = 断开远程取数
        pendingCall = null
        removeView(panelView)
        panelView = null
        panelParams = null
        tvPanelTitle = null
        llContent = null
        llTabs = null
        tabViews.clear()
        currentData = null
        activeTab = 0
        state = STATE_QUARTER
    }

    // ===== 远程取数 / 渲染 =====
    private fun loadContent() {
        pendingCall?.cancel()
        val tenantId = IdentityStore.tenantId(this)
        val mainCardNo = IdentityStore.mainCardNo(this)
        if (tenantId.isEmpty() || mainCardNo.isEmpty()) {
            showUnready(); return
        }
        val call = ContentApi.newCall(ContentApi.buildUrl(contentUrl, tenantId, mainCardNo))
        pendingCall = call
        Thread {
            try {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        mainHandler.post { if (panelView != null && !call.isCanceled()) showUnready() }
                        return@use
                    }
                    val body = resp.body?.string() ?: ""
                    val data = ContentApi.parse(body)
                    mainHandler.post {
                        if (panelView == null || call.isCanceled()) return@post
                        if (data == null || !data.matchIdentity(tenantId, mainCardNo)) {
                            showUnready()
                        } else {
                            render(data)
                        }
                    }
                }
            } catch (e: Exception) {
                if (!call.isCanceled()) mainHandler.post { if (panelView != null) showUnready() }
            }
        }.start()
    }

    private fun showUnready() {
        render(
            ContentData(
                IdentityStore.tenantId(this),
                IdentityStore.mainCardNo(this),
                "生成结果示例",
                listOf(
                    ContentModule(
                        "朋友圈",
                        listOf(
                            "今天登顶的那一刻，云雾在脚下翻涌，像踩进了一幅会流动的水墨画。",
                            "第一次认真把日常拍成九宫格，才发现生活真的值得被一寸寸记录。",
                            "陪孩子读了一下午绘本，他问我为什么树叶会变黄，我竟一时答不上来。",
                            "加班到深夜，楼下便利店的热豆浆和三明治，成了今天最治愈的瞬间。",
                            "把阳台的绿植重新摆了一遍，小空间立刻有了生命力，心情也跟着亮起来。",
                            "周末自驾进山，车窗外是成片的风车田，风从耳边呼呼吹过，整个人都松了。"
                        )
                    ),
                    ContentModule(
                        "小红书",
                        listOf(
                            "标题：5 个让阳台秒变治愈角落的小技巧，亲测有效！",
                            "正文开头：先别急着丢旧物，这几招能让你的阳台焕然一新。",
                            "清单点：① 换一束暖光灯 ② 加一个懒人沙发 ③ 摆几盆好养的多肉。",
                            "结尾互动：你家的阳台现在是什么样？评论区晒给我看看。",
                            "关键词：阳台改造、家居好物、生活仪式感、治愈系日常。"
                        )
                    ),
                    ContentModule(
                        "小绿书",
                        listOf(
                            "配图文案：图 1 改造前 / 图 2 改造后，差距肉眼可见。",
                            "把阳台的绿植重新摆了一遍，小空间立刻有了生命力，心情也跟着亮起来。",
                            "周末自驾进山，车窗外是成片的风车田，风从耳边呼呼吹过，整个人都松了。"
                        )
                    ),
                    ContentModule(
                        "抖音快手",
                        listOf(
                            "开头钩子：你有多久没有好好抬头看过一次云了？",
                            "中间情绪：在快节奏的城市里，慢下来本身就是一种勇气。",
                            "收尾升华：愿你无论走多远，都记得给自己留一刻喘息。",
                            "口播示例：大家好，今天想和大家聊聊「停下来」这件事……",
                            "结尾引导：觉得有用的话，点个关注，我们下期见。"
                        )
                    )
                )
            )
        )
    }

    private fun render(data: ContentData) {
        currentData = data
        val idx = tabIndexOfProduct(data.productType)
        activeTab = if (idx >= 0) idx else 0
        updateTabs()
        renderTab()
    }

    /** 顶部四平台导航：朋友圈 / 小红书 / 小绿书 / 抖音快手（与后台调试面板同款），点击切换内容 */
    private fun setupTabs() {
        val bar = llTabs ?: return
        bar.removeAllViews()
        tabViews.clear()
        val inflater = LayoutInflater.from(this)
        for (i in TAB_LABELS.indices) {
            val item = inflater.inflate(R.layout.overlay_tab, bar, false)
            item.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            val tv = item.findViewById<TextView>(R.id.tvTabTitle)
            val indicator = item.findViewById<View>(R.id.vTabIndicator)
            tv.text = TAB_LABELS[i]
            item.setOnClickListener { selectTab(i) }
            bar.addView(item)
            tabViews.add(TabHolder(tv, indicator))
        }
        updateTabs()
    }

    private fun selectTab(i: Int) {
        activeTab = i
        updateTabs()
        renderTab()
    }

    private fun updateTabs() {
        tabViews.forEachIndexed { i, h ->
            val on = i == activeTab
            h.title.setTextColor(if (on) 0xFF1B6EF3.toInt() else 0xFF6B7A90.toInt())
            h.title.setTypeface(h.title.typeface, if (on) Typeface.BOLD else Typeface.NORMAL)
            h.indicator.visibility = if (on) View.VISIBLE else View.INVISIBLE
        }
    }

    private fun tabIndexOfProduct(productType: String): Int {
        return when (productType.trim()) {
            "朋友圈", "朋友圈文案" -> 0
            "小红书图文" -> 1
            "小绿书图文" -> 2
            "抖音图文", "视频文案", "视频脚本", "分镜稿", "口播稿", "贴片文字", "二创" -> 3
            else -> -1
        }
    }

    private fun renderTab() {
        val container = llContent ?: return
        container.removeAllViews()
        val data = currentData ?: return
        val inflater = LayoutInflater.from(this)
        val rowParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        // 产物标题：展示在内容区顶部；标题栏固定为品牌名「智小策悬浮屏」
        if (data.title.isNotEmpty()) {
            val titleTv = TextView(this)
            titleTv.text = data.title
            titleTv.setTextColor(0xFF132A4A.toInt())
            titleTv.textSize = 16f
            titleTv.setTypeface(titleTv.typeface, Typeface.BOLD)
            titleTv.setPadding(0, 8, 0, 4)
            container.addView(titleTv, rowParams)
        }
        // 获客码（渠道暗号）：随落库产物下发，置顶独立一行，可单独复制码值
        if (data.channelCode.isNotEmpty()) {
            val codeTv = TextView(this)
            codeTv.text = "获客码：${data.channelCode}"
            codeTv.setTextColor(0xFF1B6EF3.toInt())
            codeTv.textSize = 15f
            codeTv.setTypeface(codeTv.typeface, Typeface.BOLD)
            codeTv.setPadding(0, 8, 0, 6)
            container.addView(codeTv, rowParams)
            val codeRow = inflater.inflate(R.layout.overlay_item, container, false)
            codeRow.findViewById<TextView>(R.id.tvItemText).text = data.channelCode
            codeRow.findViewById<TextView>(R.id.btnItemCopy).setOnClickListener {
                copyText(data.channelCode, it as TextView)
            }
            container.addView(codeRow, rowParams)
        }
        // 内容归属：真实产物按 product_type 落到对应平台；示例数据按模块顺序对应四个平台
        val idx = tabIndexOfProduct(data.productType)
        val items = ArrayList<String>()
        if (idx >= 0) {
            if (activeTab == idx) {
                data.modules.forEach { m -> m.items.forEach { if (it.isNotEmpty()) items.add(it) } }
            }
        } else {
            data.modules.getOrNull(activeTab)?.items?.forEach { if (it.isNotEmpty()) items.add(it) }
        }
        if (items.isEmpty()) {
            val row = inflater.inflate(R.layout.overlay_item, container, false)
            row.findViewById<TextView>(R.id.tvItemText).text = "暂无内容"
            row.findViewById<TextView>(R.id.btnItemCopy).visibility = View.GONE
            container.addView(row, rowParams)
            return
        }
        for (item in items) {
            val row = inflater.inflate(R.layout.overlay_item, container, false)
            row.findViewById<TextView>(R.id.tvItemText).text = item
            row.findViewById<TextView>(R.id.btnItemCopy).setOnClickListener {
                copyText(item, it as TextView)
            }
            container.addView(row, rowParams)
        }
    }

    private fun copyText(text: String, btn: TextView) {
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("suspend", text))
        // 点击瞬间变"已复制"置灰态，短暂停留后还原
        btn.text = "已复制"
        btn.setTextColor(0xFF9AA0A6.toInt())
        btn.postDelayed({
            btn.text = "复制"
            btn.setTextColor(0xFF1B6EF3.toInt())
        }, 1000)
        showPanelToast("内容已复制")
    }

    // ===== 悬浮屏内自绘提示条（系统 Toast 在悬浮窗上被 ROM 吞掉，改用它）=====
    private fun showPanelToast(msg: String) {
        val root = panelView as? ViewGroup ?: return
        var tv = panelToast
        if (tv == null) {
            tv = TextView(this)
            tv.setTextColor(0xFFFFFFFF.toInt())
            tv.textSize = 14f
            tv.gravity = Gravity.CENTER
            tv.setBackgroundColor(0xCC132A4A.toInt())
            val d = resources.displayMetrics.density
            val pad = (8 * d).toInt()
            tv.setPadding(pad, pad, pad, pad)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.setMargins(12, 4, 12, 4)
            tv.layoutParams = lp
            panelToast = tv
        }
        if (tv.parent == null) root.addView(tv, 1)   // 插到标题栏下方
        tv.text = msg
        tv.visibility = View.VISIBLE
        tv.removeCallbacks(hideToastRunnable)
        tv.postDelayed(hideToastRunnable, 1500)
    }

    // ===== 拖动（悬浮球）=====
    private fun bindDrag(view: View, params: WindowManager.LayoutParams) {
        var startX = 0
        var startY = 0
        var startRawX = 0f
        var startRawY = 0f
        var dragging = false
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    startRawX = ev.rawX
                    startRawY = ev.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (Math.abs(ev.rawX - startRawX) > 10 || Math.abs(ev.rawY - startRawY) > 10) {
                        dragging = true
                    }
                    if (dragging) {
                        params.x = startX + (ev.rawX - startRawX).toInt()
                        params.y = startY + (ev.rawY - startRawY).toInt()
                        wm?.updateViewLayout(v, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging) {
                        v.performClick()
                    }
                    true
                }
                else -> false
            }
        }
    }

    // ===== 长按悬浮屏顶部中区（标题文字区）：上下拖动，松手吸附回贴底 1/4 =====
    private fun bindTitleDrag(titleView: View) {
        val params = panelParams ?: return
        var downY = 0
        var downRawY = 0f
        var held = false
        var moved = false
        val longRunnable = Runnable { held = true }
        titleView.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = params.y
                    downRawY = ev.rawY
                    held = false
                    moved = false
                    v.postDelayed(longRunnable, 400)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (held) {
                        params.y = downY + (ev.rawY - downRawY).toInt()
                        if (Math.abs(ev.rawY - downRawY) > 4) moved = true
                        runCatching { wm?.updateViewLayout(panelView, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(longRunnable)
                    // 未拖动（单击）→ 吸附回贴底 1/4；长按拖动过则松手停在当前位置
                    if (!moved) applyState(STATE_QUARTER)
                    held = false
                    true
                }
                else -> false
            }
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
