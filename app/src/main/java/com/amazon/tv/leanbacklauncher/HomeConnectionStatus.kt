package com.amazon.tv.leanbacklauncher

import android.app.ActivityManager
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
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
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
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

@Suppress("DEPRECATION")
internal class HomeConnectionStatus(private val activity: MainActivity) {
    private val wifi = activity.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val connectivity = activity.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val bluetooth = (activity.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    private var wifiButton: ImageButton? = null
    private var bluetoothButton: ImageButton? = null
    private var statusDot: View? = null
    private var vpnBadge: TextView? = null
    private var ramValueView: TextView? = null
    private var storageValueView: TextView? = null
    private var cpuValueView: TextView? = null
    private var registered = false
    private var monitorJob: Job? = null
    private var statsJob: Job? = null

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

        status.findViewById<ImageButton>(R.id.home_settings_button)?.setOnClickListener {
            openSystemSettings()
        }

        status.findViewById<ImageButton>(R.id.home_power_button)?.setOnClickListener {
            showPowerMenu()
        }

        setupTopCenterOverlay()
        setupBottomDashboard()
        update()
    }

    private fun openSystemSettings() {
        val cmd = "for act in com.amazon.tv.settings.v2/.tv.MainSettingsActivity " +
            "com.amazon.tv.settings.v2/.tv.settings.SettingsActivity " +
            "com.amazon.tv.settings.v2/.tv.my_fire_tv.MyFireTVActivity; do " +
            "out=\$(am start -n \"\$act\" 2>&1); " +
            "echo \"\$out\" | grep -qi Error || exit 0; done; " +
            "out=\$(am start -a com.amazon.device.settings.action.SETTINGS 2>&1); " +
            "echo \"\$out\" | grep -qi Error || exit 0; " +
            "am start -a android.settings.SETTINGS"
        runRootCommand(cmd, "Opening Settings...")
    }

    private fun showPowerMenu() {
        val options = arrayOf("Turn Off TV", "Reboot", "Restart Launcher")
        AlertDialog.Builder(activity)
            .setTitle("Power Menu")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> runRootCommand("cmd hdmi_control standby 2>/dev/null; input keyevent 26", "Turning Off TV...")
                    1 -> runRootCommand("reboot", "Rebooting...")
                    2 -> {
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

        val container = LinearLayout(activity).apply {
            tag = OVERLAY_TAG
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
            isClickable = false
        }

        val dotSize = dp(10)
        val dot = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dotSize, dotSize)
            background = createCircleDrawable(COLOR_ORANGE)
        }

        val badge = TextView(activity).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#CC1B5E20"))
                setStroke(dp(1), Color.parseColor("#66BB6A"))
            }
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(8)
            }
        }

        container.addView(dot)
        container.addView(badge)

        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            topMargin = dp(18)
        }

        contentRoot.addView(container, params)
        statusDot = dot
        vpnBadge = badge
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
        update()
        startMonitoring()
    }

    fun stop() {
        if (registered) {
            activity.unregisterReceiver(receiver)
            registered = false
        }
        monitorJob?.cancel()
        monitorJob = null
        statsJob?.cancel()
        statsJob = null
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

    private suspend fun checkInternetAndVpn() {
        val hasNetwork = isNetworkConnected()
        if (!hasNetwork) {
            withContext(Dispatchers.Main) {
                statusDot?.background = createCircleDrawable(COLOR_RED)
                vpnBadge?.visibility = View.GONE
            }
            return
        }

        val localVpn = isLocalVpnActive()
        val result = withContext(Dispatchers.IO) { fetchIpInfo() }

        withContext(Dispatchers.Main) {
            if (result == null) {
                statusDot?.background = createCircleDrawable(COLOR_ORANGE)
                if (localVpn) {
                    vpnBadge?.text = "VPN"
                    vpnBadge?.visibility = View.VISIBLE
                } else {
                    vpnBadge?.visibility = View.GONE
                }
            } else {
                statusDot?.background = createCircleDrawable(COLOR_GREEN)
                val isVpn = localVpn || result.isLikelyVpn
                if (isVpn) {
                    val code = result.countryCode.ifBlank { "ON" }
                    vpnBadge?.text = "VPN • $code"
                    vpnBadge?.visibility = View.VISIBLE
                } else {
                    vpnBadge?.visibility = View.GONE
                }
            }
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

    companion object {
        private const val OVERLAY_TAG = "gemini_top_center_status"
        private const val DASHBOARD_TAG = "gemini_bottom_dashboard"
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
