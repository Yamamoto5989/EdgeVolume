package jp.yamamoto5989.edgevolume

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** 設定画面 */
class MainActivity : Activity() {

    private lateinit var settings: SettingsManager
    private lateinit var switchEnabled: Switch
    private lateinit var textStatus: TextView
    private lateinit var textPermission: TextView
    private lateinit var buttonPermission: Button
    private lateinit var textBarWidth: TextView
    private lateinit var seekBarWidth: SeekBar
    private lateinit var textBarHeight: TextView
    private lateinit var seekBarHeight: SeekBar

    private val handler = Handler(Looper.getMainLooper())
    private val refreshRunnable = Runnable { refreshUi() }

    private var updatingUi = false
    /** 権限が無い状態で有効化しようとした → 権限許可後に戻ってきたら有効化する */
    private var pendingEnable = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        settings = SettingsManager(this)
        switchEnabled = findViewById(R.id.switchEnabled)
        textStatus = findViewById(R.id.textStatus)
        textPermission = findViewById(R.id.textPermission)
        buttonPermission = findViewById(R.id.buttonPermission)
        textBarWidth = findViewById(R.id.textBarWidth)
        seekBarWidth = findViewById(R.id.seekBarWidth)
        textBarHeight = findViewById(R.id.textBarHeight)
        seekBarHeight = findViewById(R.id.seekBarHeight)

        switchEnabled.setOnCheckedChangeListener { _, checked ->
            if (!updatingUi) onToggle(checked)
        }
        buttonPermission.setOnClickListener { openOverlaySettings() }

        setupSizeSeekBar(
            seekBarWidth, textBarWidth,
            SettingsManager.BAR_WIDTH_MIN, SettingsManager.BAR_WIDTH_MAX, settings.barWidthDp,
        ) { settings.barWidthDp = it }
        setupSizeSeekBar(
            seekBarHeight, textBarHeight,
            SettingsManager.BAR_HEIGHT_MIN, SettingsManager.BAR_HEIGHT_MAX, settings.barHeightDp,
        ) { settings.barHeightDp = it }
    }

    private fun setupSizeSeekBar(
        seekBar: SeekBar,
        label: TextView,
        min: Int,
        max: Int,
        value: Int,
        onChanged: (Int) -> Unit,
    ) {
        // max → min の順に設定（minが既定max=100を超えると丸められるため）
        seekBar.max = max
        seekBar.min = min
        seekBar.progress = value
        label.text = getString(R.string.size_value_dp, value)
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) onChanged(progress)
                label.text = getString(R.string.size_value_dp, progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar) {}
            override fun onStopTrackingTouch(seekBar: SeekBar) {}
        })
    }

    override fun onResume() {
        super.onResume()
        val canDraw = Settings.canDrawOverlays(this)
        if (pendingEnable && canDraw) {
            settings.isEnabled = true
        }
        pendingEnable = false
        if (settings.isEnabled && canDraw && !EdgeVolumeService.isRunning) {
            EdgeVolumeService.start(this)
        }
        refreshUi()
        scheduleRefresh()
    }

    override fun onPause() {
        handler.removeCallbacks(refreshRunnable)
        super.onPause()
    }

    private fun onToggle(checked: Boolean) {
        if (checked) {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, R.string.toast_need_permission, Toast.LENGTH_LONG).show()
                pendingEnable = true
                refreshUi()
                openOverlaySettings()
                return
            }
            settings.isEnabled = true
            EdgeVolumeService.start(this)
        } else {
            settings.isEnabled = false
            EdgeVolumeService.stop(this)
        }
        refreshUi()
        scheduleRefresh()
    }

    private fun scheduleRefresh() {
        handler.removeCallbacks(refreshRunnable)
        handler.postDelayed(refreshRunnable, 400)
    }

    private fun refreshUi() {
        val canDraw = Settings.canDrawOverlays(this)

        updatingUi = true
        switchEnabled.isChecked = settings.isEnabled
        updatingUi = false

        textPermission.setText(if (canDraw) R.string.permission_granted else R.string.permission_denied)
        textPermission.setTextColor(if (canDraw) 0xFF2E7D32.toInt() else 0xFFC62828.toInt())

        textStatus.setText(
            when {
                EdgeVolumeService.isRunning -> R.string.status_running
                settings.isEnabled && !canDraw -> R.string.status_no_permission
                else -> R.string.status_stopped
            }
        )
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName"),
        )
        try {
            startActivity(intent)
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
    }
}
