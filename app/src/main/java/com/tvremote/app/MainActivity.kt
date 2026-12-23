package com.tvremote.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity(), AdbClient.Listener {

    private lateinit var adbClient: AdbClient
    private lateinit var statusDot: View
    private lateinit var tvIpLabel: TextView
    private lateinit var tvVersionBadge: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnUpdate: MaterialButton
    private lateinit var etTextInput: EditText

    private val prefs by lazy { getSharedPreferences("tv_remote_prefs", Context.MODE_PRIVATE) }

    private var tvIp: String
        get() = prefs.getString("tv_ip", DEFAULT_TV_IP) ?: DEFAULT_TV_IP
        set(value) = prefs.edit().putString("tv_ip", value).apply()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusDot = findViewById(R.id.statusDot)
        tvIpLabel = findViewById(R.id.tvIpLabel)
        tvVersionBadge = findViewById(R.id.tvVersionBadge)
        tvStatus = findViewById(R.id.tvStatus)
        btnUpdate = findViewById(R.id.btnUpdate)
        etTextInput = findViewById(R.id.etTextInput)

        adbClient = AdbClient(applicationContext)
        adbClient.setListener(this)

        tvIpLabel.text = "거실 TV"
        tvVersionBadge.text = "v${AppUpdateManager.getCurrentVersionName(this)}"

        findViewById<View>(R.id.ipHeaderArea).setOnClickListener { showIpEditDialog() }
        btnUpdate.setOnClickListener {
            vibrate(it)
            checkForAppUpdate()
        }
        findViewById<MaterialButton>(R.id.btnReconnect).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            adbClient.connect(tvIp, ADB_PORT)
        }

        // Utility Row
        findViewById<View>(R.id.btnPower).setOnClickListener {
            vibrate(it)
            confirmShutdownTv()
        }
        bindKey(R.id.btnInput, KeyEvent.KEYCODE_TV_INPUT)
        bindKey(R.id.btnMute, KeyEvent.KEYCODE_VOLUME_MUTE)
        bindKey(R.id.btnSettings, KeyEvent.KEYCODE_SETTINGS)

        // D-Pad (with hold-to-repeat)
        bindRepeatableKey(R.id.btnUp, KeyEvent.KEYCODE_DPAD_UP)
        bindRepeatableKey(R.id.btnDown, KeyEvent.KEYCODE_DPAD_DOWN)
        bindRepeatableKey(R.id.btnLeft, KeyEvent.KEYCODE_DPAD_LEFT)
        bindRepeatableKey(R.id.btnRight, KeyEvent.KEYCODE_DPAD_RIGHT)
        bindKey(R.id.btnOk, KeyEvent.KEYCODE_DPAD_CENTER)

        // Navigation
        bindKey(R.id.btnBack, KeyEvent.KEYCODE_BACK)
        bindKey(R.id.btnHome, KeyEvent.KEYCODE_HOME)
        bindKey(R.id.btnMenu, KeyEvent.KEYCODE_MENU)

        // Volume / Media / Channel
        bindRepeatableKey(R.id.btnVolUp, KeyEvent.KEYCODE_VOLUME_UP)
        bindRepeatableKey(R.id.btnVolDown, KeyEvent.KEYCODE_VOLUME_DOWN)
        bindKey(R.id.btnPlayPause, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        bindKey(R.id.btnRew, KeyEvent.KEYCODE_MEDIA_REWIND)
        bindKey(R.id.btnFf, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
        bindRepeatableKey(R.id.btnChUp, KeyEvent.KEYCODE_CHANNEL_UP)
        bindRepeatableKey(R.id.btnChDown, KeyEvent.KEYCODE_CHANNEL_DOWN)

        // Text input
        findViewById<MaterialButton>(R.id.btnSendText).setOnClickListener { submitTextInput() }
        etTextInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                submitTextInput()
                true
            } else false
        }

        // Quick App Launchers
        findViewById<MaterialButton>(R.id.btnAppYoutube).setOnClickListener {
            vibrate(it)
            launchQuickApp("쿠팡플레이", "com.coupang.mobile.play", "com.coupang.mobile.play/com.coupang.play.features.provision.ProvisioningActivity")
        }
        findViewById<MaterialButton>(R.id.btnAppSmartTube).setOnClickListener {
            vibrate(it)
            launchQuickApp("PeterTube", "org.smarttube.petertube", "org.smarttube.petertube/com.liskovsoft.smartyoutubetv2.tv.ui.main.SplashActivity")
        }
        findViewById<MaterialButton>(R.id.btnAppNetflix).setOnClickListener {
            vibrate(it)
            launchQuickApp("Netflix", "com.netflix.ninja", "com.netflix.ninja/.MainActivity")
        }

        autoCheckForUpdate()
    }

    override fun onStart() {
        super.onStart()
        if (!adbClient.isConnected()) {
            adbClient.connect(tvIp, ADB_PORT)
        }
    }

    override fun onStop() {
        super.onStop()
        repeatHandler.removeCallbacksAndMessages(null)
        adbClient.disconnect()
    }

    override fun onDestroy() {
        super.onDestroy()
        repeatHandler.removeCallbacksAndMessages(null)
        adbClient.setListener(null)
        adbClient.disconnect()
    }

    private val repeatHandler = Handler(Looper.getMainLooper())

    private fun bindKey(viewId: Int, keyCode: Int) {
        findViewById<View>(viewId).setOnClickListener { view ->
            vibrate(view)
            if (!adbClient.isConnected()) {
                Toast.makeText(this, "TV에 연결 중입니다. 잠시 후 다시 눌러주세요.", Toast.LENGTH_SHORT).show()
                adbClient.connect(tvIp, ADB_PORT)
                return@setOnClickListener
            }
            adbClient.sendKey(keyCode)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindRepeatableKey(viewId: Int, keyCode: Int) {
        val view = findViewById<View>(viewId)
        var repeatRunnable: Runnable? = null

        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    vibrate(v)
                    if (!adbClient.isConnected()) {
                        Toast.makeText(this, "TV에 연결 중입니다. 잠시 후 다시 눌러주세요.", Toast.LENGTH_SHORT).show()
                        adbClient.connect(tvIp, ADB_PORT)
                        return@setOnTouchListener true
                    }
                    adbClient.sendKey(keyCode)
                    val runnable = object : Runnable {
                        override fun run() {
                            if (v.isPressed && adbClient.isConnected()) {
                                adbClient.sendKey(keyCode)
                                repeatHandler.postDelayed(this, 140L)
                            }
                        }
                    }
                    repeatRunnable = runnable
                    repeatHandler.postDelayed(runnable, 360L)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    repeatRunnable?.let { repeatHandler.removeCallbacks(it) }
                    repeatRunnable = null
                    true
                }
                else -> false
            }
        }
    }

    private fun confirmShutdownTv() {
        if (!adbClient.isConnected()) {
            Toast.makeText(this, "TV에 먼저 연결해주세요.", Toast.LENGTH_SHORT).show()
            adbClient.connect(tvIp, ADB_PORT)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("TV 전원 끄기")
            .setMessage("TV 전원을 완전히 종료할까요?")
            .setPositiveButton("전원 끄기") { _, _ ->
                adbClient.shutdownTv()
                Toast.makeText(this, "TV 종료 명령을 보냈습니다.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun launchQuickApp(label: String, packageName: String, component: String) {
        if (!adbClient.isConnected()) {
            Toast.makeText(this, "TV에 연결 중입니다. 잠시 후 다시 눌러주세요.", Toast.LENGTH_SHORT).show()
            adbClient.connect(tvIp, ADB_PORT)
            return
        }
        adbClient.launchApp(packageName, component)
        Toast.makeText(this, "$label 실행 중...", Toast.LENGTH_SHORT).show()
    }

    private fun submitTextInput() {
        val text = etTextInput.text.toString().trim()
        if (text.isEmpty()) return
        if (!adbClient.isConnected()) {
            Toast.makeText(this, "TV에 먼저 연결해주세요.", Toast.LENGTH_SHORT).show()
            return
        }
        adbClient.sendText(text)
        etTextInput.text.clear()
    }

    private fun vibrate(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    private fun showIpEditDialog() {
        val input = EditText(this).apply {
            setText(tvIp)
            setSelection(text.length)
            hint = "예: 192.168.0.173"
        }
        AlertDialog.Builder(this)
            .setTitle("TV IP 주소 설정")
            .setView(input)
            .setPositiveButton("연결") { _, _ ->
                val newIp = input.text.toString().trim()
                if (newIp.isNotEmpty()) {
                    tvIp = newIp
                    tvIpLabel.text = "거실 TV"
                    adbClient.connect(tvIp, ADB_PORT)
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun autoCheckForUpdate() {
        lifecycleScope.launch {
            val result = AppUpdateManager.checkForUpdate(this@MainActivity)
            if (isFinishing || isDestroyed) return@launch
            if (result is ApkCheckResult.Available) {
                btnUpdate.iconTint = ColorStateList.valueOf(
                    ContextCompat.getColor(this@MainActivity, R.color.accent_blue)
                )
                showUpdateAvailableDialog(result)
            }
        }
    }

    private fun showUpdateAvailableDialog(result: ApkCheckResult.Available) {
        val notes = if (result.info.notes.isNotBlank()) "\n\n${result.info.notes}" else ""
        AlertDialog.Builder(this@MainActivity)
            .setTitle("새 버전 발견: v${result.info.versionName}")
            .setMessage("현재 버전: v${result.currentVersionName}$notes")
            .setPositiveButton("다운로드 및 설치") { _, _ ->
                downloadAndInstallApk(result.info.apkUrl)
            }
            .setNeutralButton("URL 설정") { _, _ -> showUpdateUrlDialog() }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun checkForAppUpdate() {
        val currentVer = AppUpdateManager.getCurrentVersionName(this)
        val checkingDialog = AlertDialog.Builder(this)
            .setTitle("업데이트 확인 (v$currentVer)")
            .setMessage("서버에서 최신 버전을 확인 중입니다...\n(${AppUpdateManager.getUpdateUrl(this)})")
            .setNegativeButton("URL 설정") { _, _ -> showUpdateUrlDialog() }
            .setPositiveButton("닫기", null)
            .show()

        lifecycleScope.launch {
            val result = AppUpdateManager.checkForUpdate(this@MainActivity)
            if (!checkingDialog.isShowing) return@launch
            checkingDialog.dismiss()

            when (result) {
                is ApkCheckResult.Available -> {
                    btnUpdate.iconTint = ColorStateList.valueOf(
                        ContextCompat.getColor(this@MainActivity, R.color.accent_blue)
                    )
                    showUpdateAvailableDialog(result)
                }
                is ApkCheckResult.UpToDate -> {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("최신 버전입니다")
                        .setMessage("현재 버전(v${result.currentVersionName})이 최신입니다.")
                        .setNeutralButton("URL 설정") { _, _ -> showUpdateUrlDialog() }
                        .setPositiveButton("확인", null)
                        .show()
                }
                is ApkCheckResult.Error -> {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("업데이트 확인 실패")
                        .setMessage("사유: ${result.message}\n\n현재 URL:\n${AppUpdateManager.getUpdateUrl(this@MainActivity)}")
                        .setNeutralButton("URL 설정") { _, _ -> showUpdateUrlDialog() }
                        .setPositiveButton("확인", null)
                        .show()
                }
            }
        }
    }

    private fun downloadAndInstallApk(apkUrl: String) {
        val progressDialog = AlertDialog.Builder(this)
            .setTitle("업데이트 다운로드 중")
            .setMessage("진행률: 0%")
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            val res = AppUpdateManager.downloadApk(this@MainActivity, apkUrl) { pct ->
                progressDialog.setMessage("진행률: $pct%")
            }
            progressDialog.dismiss()

            res.onSuccess { file ->
                val started = AppUpdateManager.installApk(this@MainActivity, file)
                if (!started) {
                    Toast.makeText(
                        this@MainActivity,
                        "'출처를 알 수 없는 앱 설치' 권한을 허용한 뒤 다시 시도해 주세요.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }.onFailure { err ->
                Toast.makeText(
                    this@MainActivity,
                    "다운로드 실패: ${err.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun showUpdateUrlDialog() {
        val input = EditText(this).apply {
            setText(AppUpdateManager.getUpdateUrl(this@MainActivity))
            setSelection(text.length)
            hint = "GitHub releases/latest 또는 update.json / .apk URL"
        }
        AlertDialog.Builder(this)
            .setTitle("업데이트 서버 URL")
            .setMessage("GitHub Releases API, update.json, 또는 .apk 직통 주소를 입력하세요.")
            .setView(input)
            .setPositiveButton("저장 후 확인") { _, _ ->
                val url = input.text.toString().trim()
                if (url.isNotEmpty()) {
                    AppUpdateManager.setUpdateUrl(this, url)
                    checkForAppUpdate()
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    override fun onStateChanged(state: AdbClient.State, message: String?) {
        runOnUiThread {
            val dotColor = when (state) {
                AdbClient.State.CONNECTED -> R.color.accent_green
                AdbClient.State.CONNECTING, AdbClient.State.WAITING_AUTH -> R.color.accent_yellow
                AdbClient.State.DISCONNECTED, AdbClient.State.ERROR -> R.color.accent_red
            }
            statusDot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, dotColor))
            tvStatus.text = message ?: state.name
        }
    }

    companion object {
        private const val DEFAULT_TV_IP = "192.168.0.173"
        private const val ADB_PORT = 5555
    }
}
