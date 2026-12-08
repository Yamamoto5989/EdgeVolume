package jp.yamamoto5989.edgevolume

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 左端14dpの透明タッチ領域と、独自の縦長音量バーを管理する。
 * 2つのウィンドウは同じ座標系（同じフラグ・gravity）で配置し、
 * タッチ位置と音量バーの表示位置がずれないようにしている。
 *
 * 音量バーのウィンドウは画面左端(x=0)から始まる横長の透明ウィンドウで、
 * その中のバーを translationX で動かして「画面端から横にスライド」させる。
 *
 * バー表示中はバーと同じ範囲に透明なタッチ用ウィンドウを重ね、
 * バーの上をスワイプしても音量を変更できるようにする（バーの位置は動かさない）。
 */
class VolumeOverlay(
    context: Context,
    private val settings: SettingsManager,
    private val volumeController: VolumeController,
) : GestureDetector.Listener {

    companion object {
        /** タッチ領域幅（固定値・設定不可） */
        const val EDGE_WIDTH_DP = 14

        private const val BAR_MARGIN_DP = 8
        private const val HIDE_DELAY_MS = 1200L

        /** 画面外→表示位置までのスライドイン時間 */
        private const val SLIDE_IN_MS = 220L
        /** 表示位置→画面外までのスライドアウト時間 */
        private const val SLIDE_OUT_MS = 200L
        /** 再ダブルタップ時に一度戻すときのスライドアウト時間（少し速め） */
        private const val SLIDE_OUT_RESHOW_MS = 140L

        /** Android 12以降、背面アプリへのタッチを妨げない上限の不透明度 */
        private const val BAR_WINDOW_ALPHA = 0.8f
    }

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())

    private val edgeWidthPx = dp(EDGE_WIDTH_DP)
    private val barMarginPx = dp(BAR_MARGIN_DP)
    /** 画面左端からバー左端までの距離 */
    private val barLeftPx = edgeWidthPx + barMarginPx

    private val gestureDetector = GestureDetector(context, this)
    private val edgeView = View(context)

    private val barView = VolumeBarView(context)
    private val barContainer = FrameLayout(context).apply {
        clipChildren = false
        addView(barView, FrameLayout.LayoutParams(1, 1).apply { leftMargin = barLeftPx })
    }
    private val barParams = createParams(1, 1, touchable = false, noLimits = true).apply {
        alpha = BAR_WINDOW_ALPHA
        title = "EdgeVolume Bar"
    }

    /** バーの上のスワイプを受けるための透明ウィンドウ（バーと同じ位置・サイズ） */
    private val barTouchView = View(context)
    private val barTouchParams = createParams(1, 1, touchable = true, noLimits = true).apply {
        title = "EdgeVolume BarTouch"
    }

    private var edgeAttached = false
    private var barAttached = false
    private var barTouchAttached = false

    // バーの上でのスワイプ
    private var barTouching = false
    private var barTouchStartY = 0f
    private var barTouchInitialLevel = 0f

    // 今回のジェスチャーで使うバーの配置（スライドアウト完了後に反映する場合がある）
    private var pendingBarWidthPx = 0
    private var pendingBarHeightPx = 0
    private var pendingBarY = 0

    private var startY = 0f
    private var initialLevel = 0f
    private var maxVolume = 0
    /** 塗りが0%〜100%で動く範囲の高さ（px）= スワイプ量の基準 */
    private var fillRangePx = 1f

    private val hideRunnable = Runnable {
        removeBarTouch()
        slideOut(SLIDE_OUT_MS) { removeBar() }
    }

    private val slideInInterpolator = DecelerateInterpolator(2f)
    private val slideOutInterpolator = AccelerateInterpolator(1.5f)

    init {
        setupEdgeTouch()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupEdgeTouch() {
        edgeView.setBackgroundColor(Color.TRANSPARENT)
        edgeView.setOnTouchListener { _, ev -> gestureDetector.onTouchEvent(ev) }
        barTouchView.setBackgroundColor(Color.TRANSPARENT)
        barTouchView.setOnTouchListener { _, ev ->
            onBarTouch(ev)
            true
        }
    }

    /** タッチ領域を設置。オーバーレイ権限がない等で失敗したら false */
    fun attach(): Boolean {
        if (edgeAttached) return true
        val params = createParams(
            edgeWidthPx, WindowManager.LayoutParams.MATCH_PARENT,
            touchable = true, noLimits = false,
        )
            .apply { title = "EdgeVolume Edge" }
        return try {
            windowManager.addView(edgeView, params)
            edgeAttached = true
            true
        } catch (e: RuntimeException) {
            false
        }
    }

    fun detach() {
        handler.removeCallbacksAndMessages(null)
        barView.animate().cancel()
        removeBar()
        if (edgeAttached) {
            try {
                windowManager.removeViewImmediate(edgeView)
            } catch (e: RuntimeException) {
            }
            edgeAttached = false
        }
    }

    // ---- GestureDetector.Listener ----

    override fun onGestureStart(y: Float) {
        handler.removeCallbacks(hideRunnable)
        maxVolume = volumeController.maxVolume
        if (maxVolume <= 0) return

        val barHeightPx = dp(settings.barHeightDp)
        fillRangePx = barView.fillRange(barHeightPx).coerceAtLeast(1f)
        startY = y
        initialLevel = volumeController.currentVolume.toFloat() / maxVolume

        // ダブルタップした高さに「現在音量の塗りの上端」が来る位置
        // （一致を優先するため画面内へのクランプはしない）
        pendingBarWidthPx = dp(settings.barWidthDp)
        pendingBarHeightPx = barHeightPx
        pendingBarY = (y - barView.fillTopFor(initialLevel, barHeightPx)).roundToInt()

        // ダブルタップ直後は音量を変更しない
        barView.setLevel(initialLevel)

        barTouching = false
        if (barAttached) {
            // 表示中（またはスライドアウト中）に再ダブルタップ → 一度戻してから新しい位置で表示
            removeBarTouch()
            slideOut(SLIDE_OUT_RESHOW_MS) {
                applyPendingLayout()
                slideIn()
            }
        } else {
            applyPendingLayout()
            barView.translationX = hiddenTranslationX()
            slideIn()
        }
    }

    override fun onGestureMove(y: Float) {
        if (maxVolume <= 0) return
        // 指の移動量をバーの塗り範囲の高さで割る → 塗りの上端が常に指と同じ高さになる
        applyLevel(initialLevel + (startY - y) / fillRangePx)
    }

    private fun applyLevel(rawLevel: Float) {
        val level = rawLevel.coerceIn(0f, 1f)
        // 切り捨て(toInt)だと下方向だけ即座に1段下がるため、四捨五入で上下対称にする
        volumeController.setVolume((level * maxVolume).roundToInt())
        // バーは段階ではなく連続値で表示して滑らかに動かす
        barView.setLevel(level)
    }

    override fun onGestureEnd() {
        finishAndScheduleHide()
    }

    // ---- バーの上でのスワイプ（2回目以降） ----

    private fun onBarTouch(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 触っている間は消さない。離したら表示時間を最初から数え直す（延長）
                handler.removeCallbacks(hideRunnable)
                maxVolume = volumeController.maxVolume
                if (maxVolume <= 0) return
                fillRangePx = barView.fillRange(barView.layoutParams.height).coerceAtLeast(1f)
                barTouchStartY = ev.rawY
                // 触った瞬間は音量を変えない（相対位置方式）
                barTouchInitialLevel = volumeController.currentVolume.toFloat() / maxVolume
                barView.setLevel(barTouchInitialLevel)
                barTouching = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (barTouching) {
                    applyLevel(barTouchInitialLevel + (barTouchStartY - ev.rawY) / fillRangePx)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (barTouching) {
                    barTouching = false
                    finishAndScheduleHide()
                }
            }
        }
    }

    /** 操作終了：バーを実際の音量にそろえ、一定時間後に隠す */
    private fun finishAndScheduleHide() {
        if (maxVolume > 0) {
            barView.setLevel(volumeController.currentVolume.toFloat() / maxVolume)
        }
        handler.removeCallbacks(hideRunnable)
        handler.postDelayed(hideRunnable, HIDE_DELAY_MS)
    }

    // ---- 音量バー ----

    /** バーが完全に画面外（左側）に隠れる translationX */
    private fun hiddenTranslationX(): Float = -(barLeftPx + barView.layoutParams.width).toFloat()

    /** 保留中のサイズ・位置をバーのウィンドウに反映（未設置なら設置する） */
    private fun applyPendingLayout() {
        val lp = barView.layoutParams as FrameLayout.LayoutParams
        lp.width = pendingBarWidthPx
        lp.height = pendingBarHeightPx
        barView.layoutParams = lp

        barParams.width = barLeftPx + pendingBarWidthPx
        barParams.height = pendingBarHeightPx
        barParams.x = 0
        barParams.y = pendingBarY

        try {
            if (barAttached) {
                windowManager.updateViewLayout(barContainer, barParams)
            } else {
                windowManager.addView(barContainer, barParams)
                barAttached = true
            }
        } catch (e: RuntimeException) {
        }

        // バーの上のスワイプを受けるウィンドウをバーと同じ位置・サイズで設置
        barTouchParams.width = pendingBarWidthPx
        barTouchParams.height = pendingBarHeightPx
        barTouchParams.x = barLeftPx
        barTouchParams.y = pendingBarY
        try {
            if (barTouchAttached) {
                windowManager.updateViewLayout(barTouchView, barTouchParams)
            } else {
                windowManager.addView(barTouchView, barTouchParams)
                barTouchAttached = true
            }
        } catch (e: RuntimeException) {
        }
    }

    private fun removeBarTouch() {
        barTouching = false
        if (!barTouchAttached) return
        try {
            windowManager.removeViewImmediate(barTouchView)
        } catch (e: RuntimeException) {
        }
        barTouchAttached = false
    }

    private fun slideIn() {
        val anim = barView.animate()
        anim.cancel()
        // 途中から始まっても速度が一定になるよう、残り距離に応じて時間を決める
        val hidden = hiddenTranslationX()
        val ratio = if (hidden != 0f) abs(barView.translationX / hidden) else 0f
        anim.translationX(0f)
            .setDuration((SLIDE_IN_MS * ratio.coerceIn(0f, 1f)).toLong().coerceAtLeast(1L))
            .setInterpolator(slideInInterpolator)
            .start()
    }

    private fun slideOut(durationMs: Long, onEnd: () -> Unit) {
        val anim = barView.animate()
        anim.cancel()
        val hidden = hiddenTranslationX()
        val ratio = if (hidden != 0f) 1f - abs(barView.translationX / hidden) else 0f
        anim.translationX(hidden)
            .setDuration((durationMs * ratio.coerceIn(0f, 1f)).toLong().coerceAtLeast(1L))
            .setInterpolator(slideOutInterpolator)
            .withEndAction { onEnd() }
            .start()
    }

    private fun removeBar() {
        removeBarTouch()
        if (!barAttached) return
        try {
            windowManager.removeViewImmediate(barContainer)
        } catch (e: RuntimeException) {
        }
        barAttached = false
    }

    // ---- 共通 ----

    private fun createParams(
        width: Int,
        height: Int,
        touchable: Boolean,
        noLimits: Boolean,
    ): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        // 音量バーは画面端からはみ出す位置にも置けるようにする
        if (noLimits) flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        return WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()
}

/**
 * 縦長の角丸ピル型音量バー。0%で下端、100%で上端まで塗りつぶす。
 * 合成モード(Xfermode)は使わず、ピル形状と塗り矩形のパス交差で描画する
 * （ソフトウェア描画のオーバーレイでも形が崩れないようにするため）。
 */
class VolumeBarView(context: Context) : View(context) {

    private var level = 0f
    private val density = context.resources.displayMetrics.density

    private val pillRect = RectF()
    private val pillPath = Path()
    private val clipPath = Path()
    private val fillPath = Path()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xCC1E1E1E.toInt()
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = 0x66FFFFFF
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    fun setLevel(value: Float) {
        val v = value.coerceIn(0f, 1f)
        if (v != level) {
            level = v
            invalidate()
        }
    }

    /** 塗りが0%〜100%で動く範囲の高さ（px） */
    fun fillRange(viewHeight: Int): Float = viewHeight - strokePaint.strokeWidth

    /** 指定音量のとき、塗りの上端がビュー上端から何pxの位置になるか */
    fun fillTopFor(level: Float, viewHeight: Int): Float {
        val inset = strokePaint.strokeWidth / 2f
        return inset + fillRange(viewHeight) * (1f - level.coerceIn(0f, 1f))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // 枠線が切れないよう半分内側に寄せる
        val inset = strokePaint.strokeWidth / 2f
        pillRect.set(inset, inset, w - inset, h - inset)
        val radius = pillRect.width() / 2f
        pillPath.reset()
        pillPath.addRoundRect(pillRect, radius, radius, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        if (width == 0 || height == 0) return

        canvas.drawPath(pillPath, trackPaint)

        if (level > 0f) {
            val top = fillTopFor(level, height)
            clipPath.reset()
            clipPath.addRect(pillRect.left, top, pillRect.right, pillRect.bottom, Path.Direction.CW)
            fillPath.reset()
            fillPath.op(pillPath, clipPath, Path.Op.INTERSECT)
            canvas.drawPath(fillPath, fillPaint)
        }

        canvas.drawPath(pillPath, strokePaint)
    }
}
