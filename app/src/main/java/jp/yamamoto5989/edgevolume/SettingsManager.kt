package jp.yamamoto5989.edgevolume

import android.content.Context

/** 設定の保存・読み込み（SharedPreferences）。タッチ領域幅14dpは固定値のため保存しない。 */
class SettingsManager(context: Context) {

    companion object {
        private const val PREFS_NAME = "edgevolume_settings"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_BAR_WIDTH = "bar_width_dp"
        private const val KEY_BAR_HEIGHT = "bar_height_dp"

        const val BAR_WIDTH_MIN = 20
        const val BAR_WIDTH_MAX = 80
        const val BAR_WIDTH_DEFAULT = 44

        const val BAR_HEIGHT_MIN = 120
        const val BAR_HEIGHT_MAX = 480
        const val BAR_HEIGHT_DEFAULT = 220
    }

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var isEnabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    /** 音量バーの横幅（dp） */
    var barWidthDp: Int
        get() = prefs.getInt(KEY_BAR_WIDTH, BAR_WIDTH_DEFAULT).coerceIn(BAR_WIDTH_MIN, BAR_WIDTH_MAX)
        set(value) = prefs.edit().putInt(KEY_BAR_WIDTH, value.coerceIn(BAR_WIDTH_MIN, BAR_WIDTH_MAX)).apply()

    /** 音量バーの高さ（dp）。スワイプ量もこの高さで決まる（バー0%〜100% = 音量0〜最大） */
    var barHeightDp: Int
        get() = prefs.getInt(KEY_BAR_HEIGHT, BAR_HEIGHT_DEFAULT).coerceIn(BAR_HEIGHT_MIN, BAR_HEIGHT_MAX)
        set(value) = prefs.edit().putInt(KEY_BAR_HEIGHT, value.coerceIn(BAR_HEIGHT_MIN, BAR_HEIGHT_MAX)).apply()
}
