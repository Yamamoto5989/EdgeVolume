package jp.yamamoto5989.edgevolume

import android.content.Context
import android.media.AudioManager

/** メディア音量（STREAM_MUSIC）のみを制御する。標準音量パネルは出さない（flags = 0）。 */
class VolumeController(context: Context) {

    private val audioManager = context.getSystemService(AudioManager::class.java)

    val maxVolume: Int
        get() = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    val currentVolume: Int
        get() = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)

    fun setVolume(volume: Int) {
        val target = volume.coerceIn(0, maxVolume)
        if (target == currentVolume) return
        try {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        } catch (e: SecurityException) {
            // 端末側の制限で変更できない場合は無視
        }
    }
}
