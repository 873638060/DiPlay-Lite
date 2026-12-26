package com.shilapi.xcertplay.network

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.shilapi.xcertplay.compat.realSdkInt
import com.shilapi.xcertplay.adb.AdbKeys
import com.shilapi.xcertplay.adb.LocalAdb
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Requests longer Wi-Fi scan intervals on Android 6. A successful readback confirms the
 * settings only. PassiveWifiEvents measures how often the firmware reports scan results.
 * Only use existing permission or an already approved local ADB connection.
 */
internal class LegacyWifiScanPause(
    context: Context,
    private val log: (String) -> Unit,
    private val control: WifiScanPauseControl = ProcessLegacyWifiScanPause,
) {
    private val app = context.applicationContext
    private val owner = Any()
    @Volatile private var closed = false

    @Synchronized
    fun pause() {
        if (closed) return
        control.acquire(app, owner, { !closed }, log)
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        control.release(app, owner, log)
    }

    internal companion object {
        internal const val TAG = "DiPlayLegacyScan"
        internal const val PAUSED_SCAN_INTERVAL_MS = "600000"

        internal val PAUSE_VALUES: LinkedHashMap<String, String> = linkedMapOf(
            "wifi_supplicant_scan_interval_ms" to PAUSED_SCAN_INTERVAL_MS,
            "wifi_scan_interval_p2p_connected_ms" to PAUSED_SCAN_INTERVAL_MS,
            "wifi_framework_scan_interval_ms" to PAUSED_SCAN_INTERVAL_MS,
            "wifi_networks_available_notification_on" to "0",
        )

        fun eligible(backend: WirelessHotspotBackend, sdk: Int = realSdkInt()): Boolean =
            sdk == Build.VERSION_CODES.M && backend != WirelessHotspotBackend.EXISTING_WIFI

        fun restoreIfNeeded(context: Context) {
            if (realSdkInt() == Build.VERSION_CODES.M) {
                ProcessLegacyWifiScanPause.recover(context.applicationContext)
            }
        }
    }
}

/** Pure JVM state machine for API 23 Global-setting scan suppression with durable journal restore. */
internal class LegacyWifiScanPauseSession(
    private val keys: List<String>,
    private val pausedValues: Map<String, String>,
    private val readSetting: (String) -> String?,
    private val writeSetting: (String, String?) -> Boolean,
    loadJournal: () -> Map<String, String?>?,
    private val saveJournal: (Map<String, String?>?) -> Boolean,
    private val accessFailure: () -> String? = { null },
) {
    private val owners = mutableSetOf<Any>()
    // SharedPreferences changes its in-memory cache even if commit() fails. Trust durable writes only.
    private var journal = loadJournal()?.takeIf { it.isNotEmpty() }?.toMap()
    var pauseResult = "idle"
        private set
    var restoreResult = "idle"
        private set

    private fun persist(entries: Map<String, String?>?): Boolean {
        if (!saveJournal(entries)) return false
        journal = entries
        return true
    }

    fun acquire(owner: Any, current: () -> Boolean): Boolean {
        pauseResult = "cancelled"
        if (!current()) return false
        if (owners.isNotEmpty()) {
            owners.add(owner)
            pauseResult = "shared"
            return true
        }
        // Never start a new lease with a stale snapshot from a failed restoration.
        if (!recover()) {
            pauseResult = "restore_pending"
            return false
        }
        accessFailure()?.let {
            pauseResult = it
            return false
        }
        try {
            // Some firmware exposes only a subset of the settings. If we cannot read them
            // all safely, leave the device unchanged instead of attempting a partial update.
            pauseResult = "read_failed"
            val snapshot = keys.associateWith(readSetting)
            if (snapshot.values.any { it != null && !numeric.matches(it) }) {
                pauseResult = "unsupported_value"
                return false
            }
            for ((key, original) in snapshot) {
                val target = pausedValues[key] ?: continue
                pauseResult = "cancelled"
                if (!current()) return false
                pauseResult = "read_failed"
                if (readSetting(key) != original) {
                    pauseResult = "external_change"
                    return false
                }
                if (original == target) continue
                pauseResult = "journal_failed"
                if (!persist(journal.orEmpty() + (key to original))) return false
                pauseResult = "write_failed"
                if (!writeSetting(key, target)) return false
                pauseResult = "readback_failed"
                if (readSetting(key) != target) return false
            }
            pauseResult = "cancelled"
            if (!current()) return false
            owners.add(owner)
            pauseResult = if (journal == null) "already_set" else "verified"
            return true
        } catch (_: Exception) {
            // Keep the stage, never include provider errors or original values in diagnostics.
            return false
        } finally {
            if (owners.isEmpty() && journal != null) recover()
        }
    }

    fun release(owner: Any): Boolean {
        owners.remove(owner)
        return recover()
    }

    fun recover(): Boolean {
        restoreResult = "leased"
        if (owners.isNotEmpty()) return true
        restoreResult = "not_needed"
        val originals = journal ?: return true
        var externalChange = false
        var writerReady = false
        for ((key, original) in originals) {
            val target = pausedValues[key] ?: continue
            try {
                restoreResult = "read_failed"
                val observed = readSetting(key)
                if (observed == target && original != target) {
                    if (!writerReady) {
                        accessFailure()?.let {
                            restoreResult = it
                            return false
                        }
                        writerReady = true
                    }
                    // Opening the writer can be slow. A driver may have changed a setting meanwhile.
                    if (readSetting(key) == target) {
                        restoreResult = "write_failed"
                        if (original != null && !numeric.matches(original)) return false
                        if (!writeSetting(key, original)) return false
                        restoreResult = "readback_failed"
                        if (readSetting(key) != original) return false
                    } else externalChange = true
                } else if (observed != original) externalChange = true
                // Forget completed keys immediately so retries cannot overwrite later user edits.
                restoreResult = "journal_failed"
                if (!persist((journal.orEmpty() - key).ifEmpty { null })) return false
            } catch (_: Exception) {
                return false
            }
        }
        restoreResult = if (externalChange) "external_change_kept" else "complete"
        return true
    }

    fun recoveryPending(): Boolean = owners.isEmpty() && journal != null

    private companion object {
        val numeric = Regex("-?[0-9]+")
    }
}

private object ProcessLegacyWifiScanPause : WifiScanPauseControl {
    private const val PREFS = "diplay_legacy_wifi_scan_pause"
    private const val JOURNAL_PENDING = "restore_pending"
    private const val ORIG_PREFIX = "orig_"
    private const val ABSENT_SENTINEL = "__ABSENT__"

    private val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor {
        Thread(it, LegacyWifiScanPause.TAG).apply { isDaemon = true }
    }
    private var adb: LocalAdb? = null
    private var session: LegacyWifiScanPauseSession? = null
    private var retry: ScheduledFuture<*>? = null

    override fun acquire(app: Context, owner: Any, current: () -> Boolean, log: (String) -> Unit) {
        enqueue(app) { state ->
            val ok = state.acquire(owner, current)
            val secure = secureSettingsStatus(app)
            val method = when {
                state.pauseResult == "shared" -> "shared-lease"
                state.pauseResult == "already_set" -> "existing"
                state.pauseResult.startsWith("adb_") -> "unavailable"
                secure == "granted" -> "WRITE_SECURE_SETTINGS"
                adb != null -> "local-adb"
                else -> "unavailable"
            }
            log("Legacy Wi-Fi scan pause settingsVerified=$ok method=$method secure=$secure " +
                "reason=${state.pauseResult} restore=${state.restoreResult} pending=${state.recoveryPending()}")
        }
    }

    override fun release(app: Context, owner: Any, log: (String) -> Unit) {
        enqueue(app) { state ->
            log("Legacy Wi-Fi scan pause lease released cleanup=${state.release(owner)} " +
                "restore=${state.restoreResult} pending=${state.recoveryPending()}")
        }
    }

    fun recover(app: Context) {
        enqueue(app) { state ->
            if (state.recoveryPending()) {
                Log.i(LegacyWifiScanPause.TAG, "Legacy Wi-Fi scan recovery restored=${state.recover()} " +
                    "reason=${state.restoreResult}")
            }
        }
    }

    private fun enqueue(app: Context, action: (LegacyWifiScanPauseSession) -> Unit) {
        worker.execute {
            val state = state(app)
            runCatching { action(state) }.onFailure {
                Log.w(LegacyWifiScanPause.TAG, "Legacy Wi-Fi scan recovery will retry", it)
            }
            adb?.close()
            adb = null
            if (state.recoveryPending()) {
                if (retry == null) {
                    retry = worker.schedule({
                        retry = null
                        recover(app)
                    }, 30, TimeUnit.SECONDS)
                }
            } else {
                retry?.cancel(false)
                retry = null
            }
        }
    }

    private fun hasWriteSecureSettings(app: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            app.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    private fun secureSettingsStatus(app: Context): String {
        if (hasWriteSecureSettings(app)) return "granted"
        return runCatching {
            val requested = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
                .requestedPermissions.orEmpty()
            if (Manifest.permission.WRITE_SECURE_SETTINGS in requested) "not_granted" else "not_declared"
        }.getOrDefault("unknown")
    }

    private fun accessFailure(app: Context): String? {
        if (hasWriteSecureSettings(app)) return null
        return try {
            val client = adb ?: LocalAdb(AdbKeys.load(app)).also { adb = it }
            when (client.connect(mayAsk = false)) {
                LocalAdb.Access.READY -> null
                LocalAdb.Access.NOT_APPROVED -> "adb_not_approved"
                LocalAdb.Access.UNREACHABLE -> "adb_unreachable"
                LocalAdb.Access.UNSUPPORTED -> "adb_unsupported"
            }
        } catch (_: Exception) {
            "adb_unavailable"
        }
    }

    // Only an empty, successful query means "absent". A failed provider lookup must not
    // create a delete-on-restore record. Query again after writes to avoid cached values.
    private fun readGlobalSetting(app: Context, key: String): String? {
        val cursor = checkNotNull(app.contentResolver.query(
            Settings.Global.getUriFor(key), arrayOf(Settings.Global.VALUE), null, null, null,
        ))
        return cursor.use {
            if (it.count == 0) null else {
                check(it.count == 1 && it.moveToFirst())
                checkNotNull(it.getString(0))
            }
        }
    }

    private fun writeGlobalSetting(app: Context, key: String, value: String?): Boolean {
        if (hasWriteSecureSettings(app)) {
            return runCatching {
                Settings.Global.putString(app.contentResolver, key, value)
            }.getOrDefault(false)
        }
        val command = if (value == null) {
            "settings delete global $key"
        } else {
            "settings put global $key $value"
        }
        val reply = adb?.shell(command) ?: return false
        return !reply.contains("Exception", ignoreCase = true) &&
            !reply.contains("Error", ignoreCase = true) &&
            !reply.contains("Permission denial", ignoreCase = true)
    }

    private fun state(app: Context): LegacyWifiScanPauseSession {
        session?.let { return it }
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val keys = LegacyWifiScanPause.PAUSE_VALUES.keys.toList()
        return LegacyWifiScanPauseSession(
            keys = keys,
            pausedValues = LegacyWifiScanPause.PAUSE_VALUES,
            readSetting = { key -> readGlobalSetting(app, key) },
            writeSetting = { key, value -> writeGlobalSetting(app, key, value) },
            loadJournal = {
                if (!prefs.getBoolean(JOURNAL_PENDING, false)) null
                else LinkedHashMap<String, String?>(keys.size).apply {
                    for (key in keys) {
                        val raw = prefs.getString(ORIG_PREFIX + key, null) ?: continue
                        put(key, if (raw == ABSENT_SENTINEL) null else raw)
                    }
                }
            },
            saveJournal = { originals ->
                val edit = prefs.edit()
                if (originals == null) {
                    edit.remove(JOURNAL_PENDING)
                    for (key in keys) edit.remove(ORIG_PREFIX + key)
                } else {
                    edit.putBoolean(JOURNAL_PENDING, true)
                    for (key in keys) {
                        if (key in originals) edit.putString(ORIG_PREFIX + key, originals[key] ?: ABSENT_SENTINEL)
                        else edit.remove(ORIG_PREFIX + key)
                    }
                }
                edit.commit()
            },
            accessFailure = { accessFailure(app) },
        ).also { session = it }
    }
}
