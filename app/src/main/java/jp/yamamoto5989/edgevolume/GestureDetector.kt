package jp.yamamoto5989.edgevolume

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.hypot

/**
 * ダブルタップ＋上下スワイプの判定。
 * 2回目のタップのDOWNで操作開始 → 指を離す（UP/CANCEL）まで操作を維持する。
 * 座標はタッチ領域ビュー内のY座標を使う（音量バーと同じ座標系）。
 */
class GestureDetector(context: Context, private val listener: Listener) {

    interface Listener {
        fun onGestureStart(y: Float)
        fun onGestureMove(y: Float)
        fun onGestureEnd()
    }

    private enum class State { IDLE, FIRST_DOWN, WAIT_SECOND, ACTIVE }

    companion object {
        /** 1回目のタップとみなす最大押下時間 */
        private const val MAX_TAP_DURATION_MS = 300L
    }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val doubleTapSlop = ViewConfiguration.get(context).scaledDoubleTapSlop
    private val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()

    private var state = State.IDLE
    private var firstDownTime = 0L
    private var firstDownX = 0f
    private var firstDownY = 0f
    private var firstUpTime = 0L

    fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val isSecondTap = state == State.WAIT_SECOND &&
                    ev.eventTime - firstUpTime <= doubleTapTimeout &&
                    abs(ev.y - firstDownY) <= doubleTapSlop
                if (isSecondTap) {
                    state = State.ACTIVE
                    listener.onGestureStart(ev.y)
                } else {
                    state = State.FIRST_DOWN
                    firstDownTime = ev.eventTime
                    firstDownX = ev.rawX
                    firstDownY = ev.y
                }
            }

            MotionEvent.ACTION_MOVE -> when (state) {
                State.ACTIVE -> listener.onGestureMove(ev.y)
                State.FIRST_DOWN -> {
                    // 1回目で指が動いたらタップではない
                    if (hypot(ev.rawX - firstDownX, ev.y - firstDownY) > touchSlop) {
                        state = State.IDLE
                    }
                }
                else -> Unit
            }

            MotionEvent.ACTION_UP -> when (state) {
                State.FIRST_DOWN -> {
                    if (ev.eventTime - firstDownTime <= MAX_TAP_DURATION_MS) {
                        state = State.WAIT_SECOND
                        firstUpTime = ev.eventTime
                    } else {
                        state = State.IDLE
                    }
                }
                State.ACTIVE -> {
                    state = State.IDLE
                    listener.onGestureEnd()
                }
                else -> state = State.IDLE
            }

            MotionEvent.ACTION_CANCEL -> {
                // システムジェスチャーにタッチを奪われた場合など
                if (state == State.ACTIVE) listener.onGestureEnd()
                state = State.IDLE
            }
        }
        return true // 14dp領域内のタッチは背面へ透過しない
    }
}
