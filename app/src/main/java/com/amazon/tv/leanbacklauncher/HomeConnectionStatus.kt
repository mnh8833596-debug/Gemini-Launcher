package com.amazon.tv.leanbacklauncher

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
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

@Suppress("DEPRECATION")
internal class HomeConnectionStatus(private val activity: MainActivity) {
    private val wifi = activity.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val connectivity = activity.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val bluetooth = (activity.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    private var wifiButton: ImageButton? = null
    private var bluetoothButton: ImageButton? = null
    private var statusDot: View? = null
    private var vpnBadge: TextView? = null
    private var registered = false
    private var monitorJob: Job? = null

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
        setupTopCenterOverlay()
        update()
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
    }

    private fun startMonitoring() {
        monitorJob?.cancel()
        monitorJob = activity.lifecycleScope.launch {
            while (isActive) {
                checkInternetAndVpn()
                delay(30_000L)
            }
        }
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
