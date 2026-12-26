package com.shilapi.xcertplay.network

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.NetworkInfo
import android.net.wifi.SupplicantState
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import java.io.Closeable

/** API 23 only. Observe system notifications without requesting scans or reading network identities. */
internal class PassiveWifiEvents(private val context: Context) : Closeable {
    private val scans = Times()
    private val groups = Times()
    @Volatile private var lastScanUpdated: String = "none"
    @Volatile private var lastP2pDetail: String = "none"
    private var registered = false
    private var attempted = false
    private val receiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                WifiManager.SCAN_RESULTS_AVAILABLE_ACTION -> {
                    scans.add(System.nanoTime() / 1_000_000)
                    lastScanUpdated = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M &&
                        intent.hasExtra(WifiManager.EXTRA_RESULTS_UPDATED)
                    ) {
                        intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false).toString()
                    } else {
                        "unknown"
                    }
                }
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    groups.add(System.nanoTime() / 1_000_000)
                    val netInfo = intent.getParcelableExtra<NetworkInfo>(WifiP2pManager.EXTRA_NETWORK_INFO)
                    val p2pInfo = intent.getParcelableExtra<WifiP2pInfo>(WifiP2pManager.EXTRA_WIFI_P2P_INFO)
                    val state = netInfo?.detailedState?.name ?: netInfo?.state?.name ?: "unknown"
                    val reason = netInfo?.reason?.takeIf { it.isNotBlank() }?.replace(' ', '_') ?: "none"
                    val formed = p2pInfo?.groupFormed?.toString() ?: "unknown"
                    lastP2pDetail = "state=$state/reason=$reason/groupFormed=$formed"
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag", "MissingPermission")
    fun sample(): String {
        if (!attempted) {
            attempted = true
            registered = runCatching {
                context.registerReceiver(receiver, IntentFilter().apply {
                    addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
                    addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
                })
            }.isSuccess
        }
        val state = runCatching {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val info = wifi?.connectionInfo
            when {
                wifi?.isWifiEnabled == false -> "off"
                info == null -> "unknown"
                info.supplicantState == SupplicantState.COMPLETED -> "associated staMHz=${info.frequency}"
                else -> "unassociated"
            }
        }.getOrDefault("unknown")
        return "sampleMonoMs=${System.nanoTime() / 1_000_000} sta=$state observing=$registered " +
            "scanResultMonoMs=${scans.take()} scanUpdated=$lastScanUpdated " +
            "p2pChangeMonoMs=${groups.take()} p2pLast=$lastP2pDetail"
    }

    override fun close() {
        if (registered) runCatching { context.unregisterReceiver(receiver) }
        registered = false
    }

    internal class Times {
        private val items = LongArray(6)
        private var count = 0
        @Synchronized fun add(value: Long) {
            if (count < items.size) items[count] = value
            count++
        }
        @Synchronized fun take(): String {
            val result = "$count[${items.take(count.coerceAtMost(items.size)).joinToString(",")}]"
            count = 0
            return result
        }
    }
}
