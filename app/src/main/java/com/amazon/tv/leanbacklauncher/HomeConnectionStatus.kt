package com.amazon.tv.leanbacklauncher

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

@Suppress("DEPRECATION")
internal class HomeConnectionStatus(private val activity: MainActivity) {
    private val wifi = activity.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val connectivity = activity.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val bluetooth = (activity.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    private val prefs by lazy { PreferenceManager.getDefaultSharedPreferences(activity) }

    private var wifiButton: ImageButton? = null
    private var bluetoothButton: ImageButton? = null
    private var statusDotContainer: FrameLayout? = null
    private var statusDot: View? = null
    private var vpnLockContainer: FrameLayout? = null
    private var vpnLockView: LockIconView? = null
    private var activePopup: PopupWindow? = null
    private var ramValueView: TextView? = null
    private var storageValueView: TextView? = null
    private var cpuValueView: TextView? = null
    private var screensaverContainer: FrameLayout? = null
    private var screensaverBg: GeminiScreensaverView? = null
    private var registered = false
    private var monitorJob: Job? = null
    private var statsJob: Job? = null
    private var idleJob: Job? = null
    private var focusListener: ViewTreeObserver.OnGlobalFocusChangeListener? = null

    private var netStatusText = "Reconnecting"
    private var vpnStatusText = "Disconnected"

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            update()
            triggerImmediateCheck()
        }
    }

    fun bind(status: View) {
        wifiButton = status.findViewById(R.id.home_network_button)
        bluetoothButton = status.findViewById<ImageButton>(R.id.home_bluetooth_button).apply {
            val intent = Intent("android.settings.CONTROLLERS_SETTINGS")
                .setPackage("com.amazon.tv.settings.v2")
                .takeIf { it.resolveActivity(activity.packageManager) != null }
                ?: Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                    .takeIf { it.resolveActivity(activity.packageManager) != null }
            visibility = if (HomeAppearance.showBluetooth(activity) && bluetooth != null && intent != null)
                View.VISIBLE else View.GONE
            setOnClickListener { intent?.let(activity::startActivity) }
        }

        enlargeTopClock(status)
        setupTopCenterOverlay()
        setupTopRightDate()
        setupBottomDashboard()
        setupScreensaverOverlay()

        status.post {
            enlargeTopClock(status)
            val editBtn = status.findViewById<ImageButton>(R.id.home_edit_button)
            val settingsBtn = status.findViewById<ImageButton>(R.id.home_settings_button)
            val powerBtn = status.findViewById<ImageButton>(R.id.home_power_button)

            val pill = editBtn?.parent as? ViewGroup
            val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content)
            if (pill != null && contentRoot != null && pill.parent != contentRoot) {
                (pill.parent as? ViewGroup)?.removeView(pill)
                val pillParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.START
                ).apply {
                    topMargin = dp(14)
                    marginStart = dp(48)
                }
                contentRoot.addView(pill, pillParams)
                screensaverContainer?.bringToFront()
            }

            attachTooltip(editBtn) { "Edit Launcher" }
            attachTooltip(settingsBtn) { "System Settings" }
            attachTooltip(powerBtn) { "Power" }

            settingsBtn?.setOnClickListener { showSystemSettingsMenu() }
            powerBtn?.setOnClickListener { showPowerMenu() }
        }

        update()
    }

    private fun enlargeTopClock(view: View) {
        if (view is TextClock && view.tag != DATE_TAG && view.tag != SAVER_CLOCK_TAG) {
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            view.typeface = Typeface.DEFAULT_BOLD
            view.setTextColor(Color.WHITE)
        } else if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                enlargeTopClock(view.getChildAt(i))
            }
        }
    }

    private fun attachTooltip(view: View?, textProvider: () -> String) {
        view ?: return
        val existing = view.onFocusChangeListener
        view.setOnFocusChangeListener { v, hasFocus ->
            existing?.onFocusChange(v, hasFocus)
            if (hasFocus) {
                showTooltipUnder(v, textProvider())
            } else {
                v.post {
                    val focused = activity.currentFocus
                    if (focused != statusDotContainer &&
                        focused != vpnLockContainer &&
                        focused?.id != R.id.home_edit_button &&
                        focused?.id != R.id.home_settings_button &&
                        focused?.id != R.id.home_power_button
                    ) {
                        dismissTooltip()
                    }
                }
            }
        }
    }

    private fun showTooltipUnder(anchor: View, text: String) {
        if (!anchor.isAttachedToWindow || activity.isFinishing) return
        dismissTooltip()
        val tv = TextView(activity).apply {
            this.text = text
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(4), dp(12), dp(4))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#E6181C24"))
                setStroke(dp(1), Color.parseColor("#55FFFFFF"))
            }
        }
        val popup = PopupWindow(
            tv,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            false
        ).apply {
            isTouchable = false
            isFocusable = false
        }
        try {
            popup.showAsDropDown(anchor, 0, dp(6))
        } catch (_: Throwable) {
        }
        activePopup = popup
    }

    private fun dismissTooltip() {
        try {
            activePopup?.dismiss()
        } catch (_: Throwable) {
        }
        activePopup = null
    }

    private fun setupTopRightDate() {
        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        contentRoot.findViewWithTag<View>(DATE_TAG)?.let { contentRoot.removeView(it) }

        val dateClock = TextClock(activity).apply {
            tag = DATE_TAG
            format12Hour = "EEEE, d MMMM yyyy"
            format24Hour = "EEEE, d MMMM yyyy"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            isFocusable = false
            isClickable = false
        }

        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END
        ).apply {
            topMargin = dp(44)
            marginEnd = dp(50)
        }
        contentRoot.addView(dateClock, params)
    }

    private fun setupScreensaverOverlay() {
        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        contentRoot.findViewWithTag<View>(SCREENSAVER_TAG)?.let { contentRoot.removeView(it) }

        val container = FrameLayout(activity).apply {
            tag = SCREENSAVER_TAG
            visibility = View.GONE
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            setOnClickListener { hideScreensaver() }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN) {
                    hideScreensaver()
                    keyCode == KeyEvent.KEYCODE_BACK
                } else {
                    false
                }
            }
        }

        val bg = GeminiScreensaverView(activity).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val clockBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isFocusable = false
            isClickable = false
        }

        val bigClock = TextClock(activity).apply {
            tag = SAVER_CLOCK_TAG
            format12Hour = "h:mm:ss"
            format24Hour = "h:mm:ss"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 112f)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            letterSpacing = 0.03f
            setShadowLayer(16f, 0f, 5f, Color.BLACK)
            gravity = Gravity.CENTER
            isFocusable = false
            isClickable = false
        }

        val bigDate = TextClock(activity).apply {
            tag = SAVER_CLOCK_TAG
            format12Hour = "EEEE, d MMMM yyyy"
            format24Hour = "EEEE, d MMMM yyyy"
            setTextColor(Color.parseColor("#F0FFFFFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setShadowLayer(10f, 0f, 3f, Color.BLACK)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
            isFocusable = false
            isClickable = false
        }

        clockBox.addView(bigClock)
        clockBox.addView(bigDate)

        container.addView(bg)
        container.addView(
            clockBox,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        contentRoot.addView(
            container,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        screensaverContainer = container
        screensaverBg = bg
    }

    private fun getScreensaverDelayMs(): Long {
        val minutes = prefs.getInt(KEY_SCREENSAVER_MINUTES, 5).coerceIn(1, 60)
        return minutes * 60_000L
    }

    private fun isBlackScreensaver(): Boolean {
        return prefs.getBoolean(KEY_SCREENSAVER_BLACK, false)
    }

    private fun showScreensaver() {
        val container = screensaverContainer ?: return
        val bg = screensaverBg ?: return
        dismissTooltip()
        bg.setPureBlackMode(isBlackScreensaver())
        container.bringToFront()
        container.alpha = 0f
        container.visibility = View.VISIBLE
        container.keepScreenOn = true
        bg.startMotion()
        container.requestFocus()
        container.animate().alpha(1f).setDuration(600L).start()
    }

    fun hideScreensaver(): Boolean {
        val container = screensaverContainer ?: return false
        if (container.visibility != View.VISIBLE) return false
        container.keepScreenOn = false
        screensaverBg?.stopMotion()
        container.visibility = View.GONE
        activity.findViewById<View>(R.id.main_list_view)?.requestFocus()
        resetIdleTimer()
        return true
    }

    fun isScreensaverShowing(): Boolean = screensaverContainer?.visibility == View.VISIBLE

    private fun resetIdleTimer() {
        idleJob?.cancel()
        val delayMs = getScreensaverDelayMs()
        idleJob = activity.lifecycleScope.launch {
            delay(delayMs)
            showScreensaver()
        }
    }

    private fun showScreensaverMenu() {
        val currentMin = prefs.getInt(KEY_SCREENSAVER_MINUTES, 5)
        val styleLabel = if (isBlackScreensaver()) "Pure Black (#000000)" else "Gemini Animated Colors"
        val items = arrayOf(
            "Run Now",
            "Set Delay (Current: ${currentMin} min)",
            "Style: $styleLabel"
        )
        AlertDialog.Builder(activity)
            .setTitle("Screensaver")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showScreensaver()
                    1 -> showScreensaverDelayDialog()
                    2 -> {
                        val nextBlack = !isBlackScreensaver()
                        prefs.edit().putBoolean(KEY_SCREENSAVER_BLACK, nextBlack).apply()
                        Toast.makeText(
                            activity,
                            if (nextBlack) "Screensaver: Pure Black" else "Screensaver: Gemini Animated",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            .show()
    }

    private fun showScreensaverDelayDialog() {
        val minutesList = intArrayOf(2, 5, 10, 15, 30)
        val labels = arrayOf("2 minutes", "5 minutes", "10 minutes", "15 minutes", "30 minutes")
        AlertDialog.Builder(activity)
            .setTitle("Screensaver Delay")
            .setItems(labels) { _, index ->
                val chosen = minutesList[index]
                prefs.edit().putInt(KEY_SCREENSAVER_MINUTES, chosen).apply()
                resetIdleTimer()
                Toast.makeText(activity, "Delay set to $chosen min", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showSystemSettingsMenu() {
        val options = arrayOf(
            "Display & Sounds",
            "Applications",
            "My Fire TV",
            "Network & Wi-Fi",
            "Remotes & Bluetooth"
        )
        AlertDialog.Builder(activity)
            .setTitle("System Settings")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> runRootCommand(
                        "am start -n com.amazon.tv.settings.v2/.tv.display_sounds.DisplayAndSoundsActivity",
                        "Opening Display & Sounds..."
                    )
                    1 -> runRootCommand(
                        "am start -n com.amazon.tv.settings.v2/.tv.applications.ApplicationsActivity",
                        "Opening Applications..."
                    )
                    2 -> runRootCommand(
                        "am start -n com.amazon.tv.settings.v2/.tv.device.DeviceActivity",
                        "Opening My Fire TV..."
                    )
                    3 -> runRootCommand(
                        "am start -n com.amazon.tv.settings.v2/.tv.network.NetworkActivity",
                        "Opening Network..."
                    )
                    4 -> runRootCommand(
                        "am start -n com.amazon.tv.settings.v2/.tv.controllers_bluetooth_devices.ControllersAndBluetoothActivity",
                        "Opening Bluetooth..."
                    )
                }
            }
            .show()
    }

    private fun showPowerMenu() {
        val options = arrayOf("Screensaver", "Turn Off TV", "Reboot", "Restart Launcher")
        AlertDialog.Builder(activity)
            .setTitle("Power Menu")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showScreensaverMenu()
                    1 -> runRootCommand(
                        "settings put global hdmi_control_enabled 1; " +
                            "settings put global hdmi_control_auto_device_off_enabled 1; " +
                            "cmd hdmi_control standby 2>/dev/null; " +
                            "input keyevent 223",
                        "Turning Off TV..."
                    )
                    2 -> runRootCommand("reboot", "Rebooting...")
                    3 -> {
                        val comp = activity.componentName.flattenToShortString()
                        runRootCommand("am force-stop ${activity.packageName} && am start -n $comp", "Restarting...")
                    }
                }
            }
            .show()
    }

    private fun setupTopCenterOverlay() {
        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        contentRoot.findViewWithTag<View>(OVERLAY_TAG)?.let { contentRoot.removeView(it) }

        val iconsRow = LinearLayout(activity).apply {
            tag = OVERLAY_TAG
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        val dotBox = FrameLayout(activity).apply {
            id = View.generateViewId()
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            background = createPillFocusSelector()
            setPadding(dp(8), dp(8), dp(8), dp(8))
            nextFocusDownId = R.id.main_list_view
        }

        val dot = View(activity).apply {
            layoutParams = FrameLayout.LayoutParams(dp(11), dp(11), Gravity.CENTER)
            background = createCircleDrawable(COLOR_ORANGE)
        }
        dotBox.addView(dot)

        val lockBox = FrameLayout(activity).apply {
            id = View.generateViewId()
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            background = createPillFocusSelector()
            setPadding(dp(7), dp(6), dp(7), dp(6))
            visibility = View.GONE
            nextFocusDownId = R.id.main_list_view
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6)
            }
        }

        val lock = LockIconView(activity).apply {
            layoutParams = FrameLayout.LayoutParams(dp(15), dp(15), Gravity.CENTER)
            lockColor = COLOR_RED
        }
        lockBox.addView(lock)

        dotBox.nextFocusRightId = lockBox.id
        lockBox.nextFocusLeftId = dotBox.id

        attachTooltip(dotBox) { netStatusText }
        attachTooltip(lockBox) { vpnStatusText }

        iconsRow.addView(dotBox)
        iconsRow.addView(lockBox)

        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            topMargin = dp(14)
        }

        contentRoot.addView(iconsRow, params)
        statusDotContainer = dotBox
        statusDot = dot
        vpnLockContainer = lockBox
        vpnLockView = lock
    }

    private fun createPillFocusSelector(): StateListDrawable {
        val focused = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#33FFFFFF"))
            setStroke(dp(1), Color.parseColor("#99FFFFFF"))
        }
        val normal = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.TRANSPARENT)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_pressed), focused)
            addState(intArrayOf(), normal)
        }
    }

    private fun setupBottomDashboard() {
        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        contentRoot.findViewWithTag<View>(DASHBOARD_TAG)?.let { contentRoot.removeView(it) }

        val bar = LinearLayout(activity).apply {
            tag = DASHBOARD_TAG
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
        }

        val ramPair = createStatCard("RAM", "Loading...", "Clear RAM") {
            runRootCommand("am kill-all && sync && echo 3 > /proc/sys/vm/drop_caches", "RAM Cleared", true)
        }
        val ramCard = ramPair.first.apply { id = View.generateViewId() }
        ramValueView = ramPair.second

        val storagePair = createStatCard("STORAGE", "Loading...", "Clear Cache") {
            runRootCommand(
                "pm trim-caches 999G 2>/dev/null; rm -rf /data/data/*/cache/* /sdcard/Android/data/*/cache/* 2>/dev/null",
                "Cache Cleared",
                true
            )
        }
        val storageCard = storagePair.first.apply { id = View.generateViewId() }
        storageValueView = storagePair.second

        val cpuPair = createStatCard("CPU TEMP", "Loading...", "Kill Background") {
            runRootCommand("am kill-all", "Background Apps Killed", true)
        }
        val cpuCard = cpuPair.first.apply { id = View.generateViewId() }
        cpuValueView = cpuPair.second

        ramCard.nextFocusRightId = storageCard.id
        storageCard.nextFocusLeftId = ramCard.id
        storageCard.nextFocusRightId = cpuCard.id
        cpuCard.nextFocusLeftId = storageCard.id

        ramCard.nextFocusUpId = R.id.main_list_view
        storageCard.nextFocusUpId = R.id.main_list_view
        cpuCard.nextFocusUpId = R.id.main_list_view

        activity.findViewById<View>(R.id.main_list_view)?.nextFocusDownId = ramCard.id

        bar.addView(ramCard)
        bar.addView(storageCard)
        bar.addView(cpuCard)

        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply {
            bottomMargin = dp(24)
        }

        contentRoot.addView(bar, params)
    }

    private fun createStatCard(
        title: String,
        initialValue: String,
        actionHint: String,
        onClick: () -> Unit
    ): Pair<LinearLayout, TextView> {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            background = createCardSelector()
            setPadding(dp(22), dp(14), dp(22), dp(14))
            layoutParams = LinearLayout.LayoutParams(dp(200), dp(88)).apply {
                marginStart = dp(10)
                marginEnd = dp(10)
            }
            setOnClickListener { onClick() }
        }

        val titleTv = TextView(activity).apply {
            text = title
            setTextColor(Color.parseColor("#9AA0A6"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        val valueTv = TextView(activity).apply {
            text = initialValue
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, dp(3), 0, dp(2))
        }

        val hintTv = TextView(activity).apply {
            text = actionHint
            setTextColor(Color.parseColor("#669DF6"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            gravity = Gravity.CENTER
        }

        card.addView(titleTv)
        card.addView(valueTv)
        card.addView(hintTv)
        return Pair(card, valueTv)
    }

    private fun createCardSelector(): StateListDrawable {
        val normal = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            setColor(Color.parseColor("#CC141414"))
            setStroke(dp(1), Color.parseColor("#33FFFFFF"))
        }
        val focused = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            setColor(Color.parseColor("#E61F2937"))
            setStroke(dp(2), Color.parseColor("#4285F4"))
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_pressed), focused)
            addState(intArrayOf(), normal)
        }
    }

    private fun runRootCommand(cmd: String, toastMsg: String, refreshAfter: Boolean = false) {
        activity.lifecycleScope.launch(Dispatchers.IO) {
            val ok = try {
                val proc = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
                proc.waitFor() == 0
            } catch (_: Throwable) {
                false
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    activity,
                    if (ok) toastMsg else "Root permission required",
                    Toast.LENGTH_SHORT
                ).show()
            }
            if (refreshAfter) {
                delay(1000L)
                updateSystemStats()
            }
        }
    }

    fun start() {
        if (!registered) {
            val filter = IntentFilter().apply {
                addAction(WifiManager.RSSI_CHANGED_ACTION)
                addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
                addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
                addAction(ConnectivityManager.CONNECTIVITY_ACTION)
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            }
            activity.registerReceiver(receiver, filter)
            registered = true
        }
        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content)
        if (focusListener == null && contentRoot != null) {
            focusListener = ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
                if (newFocus != screensaverContainer) {
                    resetIdleTimer()
                }
            }
            contentRoot.viewTreeObserver.addOnGlobalFocusChangeListener(focusListener)
        }
        update()
        startMonitoring()
        resetIdleTimer()
    }

    fun stop() {
        dismissTooltip()
        if (registered) {
            activity.unregisterReceiver(receiver)
            registered = false
        }
        focusListener?.let {
            activity.findViewById<ViewGroup>(android.R.id.content)?.viewTreeObserver?.removeOnGlobalFocusChangeListener(it)
        }
        focusListener = null
        monitorJob?.cancel()
        monitorJob = null
        statsJob?.cancel()
        statsJob = null
        idleJob?.cancel()
        idleJob = null
        screensaverContainer?.apply {
            keepScreenOn = false
            visibility = View.GONE
        }
        screensaverBg?.stopMotion()
    }

    private fun startMonitoring() {
        monitorJob?.cancel()
        monitorJob = activity.lifecycleScope.launch {
            while (isActive) {
                checkInternetAndVpn()
                delay(30_000L)
            }
        }
        statsJob?.cancel()
        statsJob = activity.lifecycleScope.launch {
            while (isActive) {
                updateSystemStats()
                delay(5_000L)
            }
        }
    }

    private fun updateSystemStats() {
        activity.lifecycleScope.launch(Dispatchers.IO) {
            val ramText = readRamText()
            val storageText = readStorageText()
            val cpuText = readCpuTempText()
            withContext(Dispatchers.Main) {
                ramValueView?.text = ramText
                storageValueView?.text = storageText
                cpuValueView?.text = cpuText
            }
        }
    }

    private fun readRamText(): String {
        return try {
            val am = activity.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return "--"
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            val totalGb = mi.totalMem / (1024.0 * 1024.0 * 1024.0)
            val usedGb = (mi.totalMem - mi.availMem) / (1024.0 * 1024.0 * 1024.0)
            String.format(Locale.US, "%.2f / %.1f GB", usedGb, totalGb)
        } catch (_: Exception) {
            "--"
        }
    }

    private fun readStorageText(): String {
        return try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val freeGb = stat.availableBytes / (1024.0 * 1024.0 * 1024.0)
            val totalGb = stat.totalBytes / (1024.0 * 1024.0 * 1024.0)
            String.format(Locale.US, "%.2f / %.1f GB", freeGb, totalGb)
        } catch (_: Exception) {
            "--"
        }
    }

    private fun readCpuTempText(): String {
        var cpuTemp: Float? = null
        var maxTemp: Float? = null
        try {
            val cmd = "for z in /sys/class/thermal/thermal_zone*; do " +
                "echo \"\$(cat \"\$z/type\" 2>/dev/null):\$(cat \"\$z/temp\" 2>/dev/null)\"; done"
            val proc = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            val lines = proc.inputStream.bufferedReader().readLines()
            proc.waitFor()
            for (line in lines) {
                val parts = line.split(":")
                if (parts.size < 2) continue
                val type = parts[0].trim().lowercase(Locale.US)
                val raw = parts[1].trim().toFloatOrNull() ?: continue
                val celsius = if (raw > 1000f) raw / 1000f else raw
                if (celsius !in 15f..115f) continue
                if (maxTemp == null || celsius > maxTemp) maxTemp = celsius
                if (type.contains("cpu") || type.contains("soc") || type.contains("mtkts") || type.contains("tsens")) {
                    if (cpuTemp == null || celsius > cpuTemp) cpuTemp = celsius
                }
            }
        } catch (_: Throwable) {
        }
        val result = cpuTemp ?: maxTemp
        return if (result != null) String.format(Locale.US, "%.0f°C", result) else "--°C"
    }

    private fun triggerImmediateCheck() {
        activity.lifecycleScope.launch {
            checkInternetAndVpn()
        }
    }

    private fun hasInstalledVpnApp(): Boolean {
        val pm = activity.packageManager
        val known = listOf(
            "com.nordvpn.android",
            "net.mullvad.mullvadvpn",
            "ch.protonvpn.android",
            "com.surfshark.vpnclient.android",
            "com.expressvpn.vpn",
            "com.wireguard.android",
            "de.blinkt.openvpn"
        )
        return known.any { pkg ->
            try {
                pm.getPackageInfo(pkg, 0)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    private suspend fun checkInternetAndVpn() {
        val hasNetwork = isNetworkConnected()
        val vpnInstalled = hasInstalledVpnApp()

        if (!hasNetwork) {
            withContext(Dispatchers.Main) {
                statusDot?.background = createCircleDrawable(COLOR_RED)
                netStatusText = "Disconnected"
                if (vpnInstalled) {
                    vpnLockContainer?.visibility = View.VISIBLE
                    vpnLockView?.lockColor = COLOR_RED
                    vpnStatusText = "Disconnected"
                } else {
                    vpnLockContainer?.visibility = View.GONE
                }
                refreshActiveTooltip()
            }
            return
        }

        val localVpn = isLocalVpnActive()
        val result = withContext(Dispatchers.IO) { fetchIpInfo() }

        withContext(Dispatchers.Main) {
            if (result == null) {
                statusDot?.background = createCircleDrawable(COLOR_ORANGE)
                netStatusText = "Reconnecting"
                if (localVpn) {
                    vpnLockContainer?.visibility = View.VISIBLE
                    vpnLockView?.lockColor = COLOR_GREEN
                    vpnStatusText = "Connected"
                } else if (vpnInstalled) {
                    vpnLockContainer?.visibility = View.VISIBLE
                    vpnLockView?.lockColor = COLOR_RED
                    vpnStatusText = "Disconnected"
                } else {
                    vpnLockContainer?.visibility = View.GONE
                }
            } else {
                statusDot?.background = createCircleDrawable(COLOR_GREEN)
                netStatusText = "Connected"
                val isVpn = localVpn || result.isLikelyVpn
                if (isVpn) {
                    val code = result.countryCode.ifBlank { "" }
                    vpnLockContainer?.visibility = View.VISIBLE
                    vpnLockView?.lockColor = COLOR_GREEN
                    vpnStatusText = if (code.isNotEmpty()) "Connected • $code" else "Connected"
                } else if (vpnInstalled) {
                    vpnLockContainer?.visibility = View.VISIBLE
                    vpnLockView?.lockColor = COLOR_RED
                    vpnStatusText = "Disconnected"
                } else {
                    vpnLockContainer?.visibility = View.GONE
                }
            }
            refreshActiveTooltip()
        }
    }

    private fun refreshActiveTooltip() {
        when (val focus = activity.currentFocus) {
            statusDotContainer -> focus?.let { showTooltipUnder(it, netStatusText) }
            vpnLockContainer -> focus?.let { showTooltipUnder(it, vpnStatusText) }
        }
    }

    private fun isNetworkConnected(): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val active = connectivity?.activeNetwork ?: return false
                val caps = connectivity.getNetworkCapabilities(active) ?: return false
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            } else {
                connectivity?.activeNetworkInfo?.isConnected == true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun isLocalVpnActive(): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val active = connectivity?.activeNetwork ?: return false
                val caps = connectivity.getNetworkCapabilities(active) ?: return false
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private data class IpCheckResult(val countryCode: String, val isLikelyVpn: Boolean)

    private fun fetchIpInfo(): IpCheckResult? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("https://ipwho.is/").openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000
                readTimeout = 4000
                requestMethod = "GET"
            }
            if (conn.responseCode != 200) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            if (!json.optBoolean("success", true)) return null

            val countryCode = json.optString("country_code", "").uppercase()
            val connectionObj = json.optJSONObject("connection")
            val isp = (connectionObj?.optString("isp", "") ?: "").lowercase()
            val org = (connectionObj?.optString("org", "") ?: "").lowercase()
            val combined = "$isp $org"

            val vpnKeywords = listOf(
                "nord", "mullvad", "proton", "surfshark", "expressvpn",
                "wireguard", "vpn", "datacamp", "m247", "packethub",
                "tzulo", "xtom", "ovh", "digitalocean", "hetzner", "linode"
            )
            val isForeign = countryCode.isNotBlank() && countryCode != "GB"
            val isVpnIsp = vpnKeywords.any { combined.contains(it) }

            IpCheckResult(countryCode, isForeign || isVpnIsp)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun update() {
        wifiButton?.takeIf { it.visibility == View.VISIBLE }?.apply {
            val wifiEnabled = try { wifi?.isWifiEnabled == true } catch (_: SecurityException) { false }
            val info = try { wifi?.connectionInfo } catch (_: SecurityException) { null }
            val connected = wifiEnabled && try {
                connectivity?.getNetworkInfo(ConnectivityManager.TYPE_WIFI)?.isConnected == true
            } catch (_: SecurityException) { false }
            if (connected && info != null) {
                val level = WifiManager.calculateSignalLevel(info.rssi, WIFI_ICONS.size)
                setImageResource(WIFI_ICONS[level])
                contentDescription = activity.getString(R.string.home_wifi_signal, level, WIFI_ICONS.lastIndex)
            } else {
                setImageResource(R.drawable.home_material_wifi_off)
                contentDescription = activity.getString(
                    if (wifiEnabled) R.string.home_wifi_disconnected else R.string.home_wifi_disabled
                )
            }
        }
        bluetoothButton?.takeIf { it.visibility == View.VISIBLE }?.apply {
            val enabled = try {
                bluetooth?.isEnabled
            } catch (_: SecurityException) {
                null
            }
            setImageResource(if (enabled == false) R.drawable.home_material_bluetooth_disabled
                else R.drawable.home_material_bluetooth)
            contentDescription = activity.getString(when (enabled) {
                true -> R.string.home_bluetooth_enabled
                false -> R.string.home_bluetooth_disabled
                null -> R.string.home_bluetooth_settings
            })
        }
    }

    private fun createCircleDrawable(color: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            activity.resources.displayMetrics
        ).toInt()
    }

    private class GeminiScreensaverView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var phase = 0f
        private var pureBlack = false
        private var animator: ValueAnimator? = null

        fun setPureBlackMode(black: Boolean) {
            pureBlack = black
            invalidate()
        }

        fun startMotion() {
            animator?.cancel()
            if (pureBlack) return
            animator = ValueAnimator.ofFloat(0f, (Math.PI * 2.0).toFloat()).apply {
                duration = 16_000L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    phase = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        fun stopMotion() {
            animator?.cancel()
            animator = null
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            if (pureBlack) {
                canvas.drawColor(Color.BLACK)
                return
            }

            canvas.drawColor(Color.parseColor("#070B14"))

            val x1 = w * (0.30f + 0.22f * cos(phase.toDouble()).toFloat())
            val y1 = h * (0.35f + 0.22f * sin(phase.toDouble()).toFloat())
            drawBlob(canvas, x1, y1, w * 0.52f, Color.parseColor("#CC2563EB"))

            val x2 = w * (0.70f + 0.22f * sin(phase.toDouble() * 0.8 + 1.0).toFloat())
            val y2 = h * (0.35f + 0.22f * cos(phase.toDouble() * 0.8 + 1.0).toFloat())
            drawBlob(canvas, x2, y2, w * 0.50f, Color.parseColor("#BB9333EA"))

            val x3 = w * (0.50f + 0.25f * cos(phase.toDouble() * 1.1 + 2.5).toFloat())
            val y3 = h * (0.70f + 0.20f * sin(phase.toDouble() * 1.1 + 2.5).toFloat())
            drawBlob(canvas, x3, y3, w * 0.55f, Color.parseColor("#B8EC4899"))

            val x4 = w * (0.25f + 0.25f * sin(phase.toDouble() * 0.9 + 4.0).toFloat())
            val y4 = h * (0.72f + 0.20f * cos(phase.toDouble() * 0.9 + 4.0).toFloat())
            drawBlob(canvas, x4, y4, w * 0.46f, Color.parseColor("#9906B6D4"))
        }

        private fun drawBlob(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int) {
            paint.shader = RadialGradient(
                cx, cy, radius,
                intArrayOf(color, Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius, paint)
        }
    }

    private class LockIconView(context: Context) : View(context) {
        var lockColor: Int = COLOR_RED
            set(value) {
                field = value
                invalidate()
            }

        private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val shacklePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            bodyPaint.color = lockColor
            shacklePaint.color = lockColor
            shacklePaint.strokeWidth = w * 0.14f

            val shackleRect = RectF(w * 0.28f, h * 0.10f, w * 0.72f, h * 0.56f)
            canvas.drawArc(shackleRect, 180f, 180f, false, shacklePaint)

            val bodyRect = RectF(w * 0.16f, h * 0.44f, w * 0.84f, h * 0.92f)
            canvas.drawRoundRect(bodyRect, w * 0.14f, w * 0.14f, bodyPaint)
        }
    }

    companion object {
        private const val OVERLAY_TAG = "gemini_top_center_status"
        private const val DATE_TAG = "gemini_top_right_date"
        private const val DASHBOARD_TAG = "gemini_bottom_dashboard"
        private const val SCREENSAVER_TAG = "gemini_animated_screensaver"
        private const val SAVER_CLOCK_TAG = "gemini_saver_clock"
        private const val KEY_SCREENSAVER_MINUTES = "gemini_screensaver_minutes"
        private const val KEY_SCREENSAVER_BLACK = "gemini_screensaver_black"
        private val COLOR_GREEN = Color.parseColor("#34C759")
        private val COLOR_ORANGE = Color.parseColor("#FF9500")
        private val COLOR_RED = Color.parseColor("#FF3B30")

        private val WIFI_ICONS = intArrayOf(
            R.drawable.home_material_signal_wifi_0_bar,
            R.drawable.home_material_network_wifi_1_bar,
            R.drawable.home_material_network_wifi_2_bar,
            R.drawable.home_material_network_wifi_3_bar,
            R.drawable.home_material_signal_wifi_4_bar,
        )
    }
}
