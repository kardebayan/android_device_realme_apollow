/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.nrmode

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
import android.telephony.AccessNetworkConstants
import android.telephony.CellSignalStrengthLte
import android.telephony.NetworkRegistrationInfo
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.TelephonyManager
import android.util.Log
import org.lineageos.nrmode.NrConfig.TAG

/**
 * TGS LteNrRatPingpongIssue: NR SA to LTE switches counted per slot; when the policy count is
 * reached within its window and LTE is good, drop SA. Recovery is left to the NrMode controllers,
 * as on stock.
 */
class PingpongControl(
    private val context: Context,
    private val handler: Handler,
    private val manager: NrModeManager,
) : SlotMonitor.Listener {
    private val slots = manager.slotCount
    private val prefs =
        context
            .createDeviceProtectedStorageContext()
            .getSharedPreferences(NrModeManager.PREFS_NAME, Context.MODE_PRIVATE)
    private val config = PingpongPolicy.load()
    private val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
    private val powerManager = context.getSystemService(PowerManager::class.java)

    private val queues = Array(slots) { ArrayDeque<Long>() }
    private val lteRsrps = IntArray(slots) { Int.MAX_VALUE }
    private val lteSnrs = IntArray(slots) { Int.MAX_VALUE }
    private val registered45g = BooleanArray(slots)
    private val lastExecutes = LongArray(slots)
    private val executeCounts = IntArray(slots) { prefs.getInt(PREF_COUNT + it, 0) }
    private val executing = BooleanArray(slots)
    private val recoveryCells = Array(slots) { "" }
    private val actionTimeouts = arrayOfNulls<Runnable>(slots)
    private val failedCells = mutableMapOf<String, Long>()

    fun start() {
        val filter =
            IntentFilter(Intent.ACTION_DATE_CHANGED).apply {
                addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            }
        context.registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == Intent.ACTION_DATE_CHANGED) {
                        Log.d(TAG, "pingpong: date changed, reset execute count")
                        for (i in 0 until slots) {
                            setExecuteCount(i, 0)
                        }
                    } else if (intent.getBooleanExtra(NrModeManager.EXTRA_STATE, false)) {
                        queues.forEach { it.clear() }
                    }
                }
            },
            filter,
            null,
            handler,
            Context.RECEIVER_EXPORTED,
        )
    }

    private fun setExecuteCount(slot: Int, count: Int) {
        executeCounts[slot] = count
        prefs.edit().putInt(PREF_COUNT + slot, count).apply()
    }

    // Scenes available on LOS: doze and Wi-Fi. Oplus deep sleep, WeChat video call and game
    // space don't exist, motion stays "still".
    private fun isSceneActive(scene: String) = scene == "doze" && powerManager.isDeviceIdleMode

    private fun isWifiConnected() =
        connectivityManager
            .getNetworkCapabilities(connectivityManager.activeNetwork)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

    private fun matchPolicy(slot: Int) =
        config.policies.firstOrNull { p ->
            p.enabled &&
                p.platform != "qcom" &&
                p.excluded.none { isSceneActive(it.trim()) } &&
                (p.scenario == "all" || isSceneActive(p.scenario)) &&
                (p.sub != "dds" || slot == manager.getDdsSlot()) &&
                (p.wifi != "false" || !isWifiConnected()) &&
                (p.wifi != "true" || isWifiConnected())
        }

    /** WeakNwIssueBase.checkDetectAllowed */
    private fun detectAllowed(slot: Int) =
        NrConfig.pingpongEnabled(context) &&
            !manager.isApm &&
            manager.isLoaded(slot) &&
            !manager.isTestSim(slot) &&
            !manager.isInCall() &&
            registered45g[slot] &&
            executeCounts.sum() < config.maxCount

    override fun onCallStateChanged(slot: Int, state: Int) {
        if (state != TelephonyManager.CALL_STATE_IDLE) {
            queues.forEach { it.clear() }
        }
    }

    override fun onSignalStrengthsChanged(slot: Int, signal: SignalStrength) {
        if (matchPolicy(slot) == null || !detectAllowed(slot)) {
            return
        }
        val lte = signal.getCellSignalStrengths(CellSignalStrengthLte::class.java).firstOrNull()
        val rsrp = lte?.rsrp ?: return
        val snr = lte.rssnr
        if (rsrp in -140..-44) {
            lteRsrps[slot] = rsrp
        }
        if (snr in -20..30) {
            lteSnrs[slot] = snr
        }
    }

    override fun onServiceStateChanged(slot: Int, oldSs: ServiceState, newSs: ServiceState) {
        if (!manager.isLoaded(slot)) {
            queues[slot].clear()
            return
        }
        if (inService(newSs) && (isRat(newSs, RAT_4G) || isRat(newSs, RAT_5G))) {
            registered45g[slot] = true
        }
        val policy = matchPolicy(slot) ?: return
        if (!detectAllowed(slot)) {
            return
        }
        if (pingpongCheck(slot, oldSs, newSs, policy)) {
            Log.i(TAG, "slot $slot NR/LTE pingpong detected ($policy)")
            onDetected(slot, policy, newSs)
        }
        if (executing[slot]) {
            val voice = ratNum(newSs.rilVoiceRadioTechnology)
            when {
                voice == RAT_2G || voice == RAT_3G -> actionsDone(slot, "drop_to_23g")
                ratNum(newSs.rilDataRadioTechnology) == RAT_5G -> actionsDone(slot, "back_to_nr")
                !inService(newSs) -> actionsDone(slot, "oos")
            }
        }
    }

    /** PingpongDetectMethod.dualRatPingpongCheck(phone, 5, 4, ...) */
    private fun pingpongCheck(
        slot: Int,
        oldSs: ServiceState,
        newSs: ServiceState,
        policy: PingpongPolicy.Policy,
    ): Boolean {
        val queue = queues[slot]
        val count = policy.count
        if (count <= 0 || policy.duration <= 0) {
            return false
        }
        val now = System.currentTimeMillis()
        if (isRat(oldSs, RAT_5G) && isRat(newSs, RAT_4G) && inService(oldSs) && inService(newSs)) {
            if (queue.size < count) {
                queue.addLast(now)
            }
            Log.d(TAG, "slot $slot NR->LTE count ${queue.size}")
            if (queue.size == count && now - queue.first() < 1000) {
                queue.clear()
            }
            if (queue.size != count) {
                return false
            }
            val first = queue.removeFirst()
            if (now - first > policy.duration * 1000L) {
                return false
            }
            queue.clear()
            return true
        }
        if (!(inService(newSs) && (isRat(newSs, RAT_5G) || isRat(newSs, RAT_4G)))) {
            queue.clear()
        }
        return false
    }

    private fun onDetected(slot: Int, policy: PingpongPolicy.Policy, ss: ServiceState) {
        // actionPreThreshCheckAllowed
        if (!preThreshPassed(lteRsrps[slot], policy.lteRsrp)) {
            Log.d(TAG, "slot $slot pingpong: LTE RSRP ${lteRsrps[slot]} too low")
            return
        }
        if (!preThreshPassed(lteSnrs[slot], policy.lteSnr)) {
            Log.d(TAG, "slot $slot pingpong: LTE SNR ${lteSnrs[slot]} too low")
            return
        }
        // startActionsMachine
        if (executing[slot]) {
            return
        }
        val cell = cellId(ss)
        val now = SystemClock.elapsedRealtime()
        failedCells[cell]?.let {
            if (now - it < CELL_FAIL_BLOCK_MS) {
                Log.d(TAG, "slot $slot pingpong: cell $cell failed recently")
                return
            }
            failedCells.remove(cell)
        }
        if (executeCounts.sum() >= config.maxCount) {
            return
        }
        if (lastExecutes[slot] != 0L && now - lastExecutes[slot] < config.interval * 1000L) {
            Log.d(TAG, "slot $slot pingpong: last action too recent")
            return
        }
        lastExecutes[slot] = now
        if (policy.keylogOnly || !policy.saBackoff) {
            return
        }
        recoveryCells[slot] = cell
        executing[slot] = true
        setExecuteCount(slot, executeCounts[slot] + 1)
        if (manager.isInCall()) {
            Log.d(TAG, "slot $slot pingpong: in call, action skipped")
        } else {
            Log.i(TAG, "slot $slot pingpong: disabling SA")
            manager.disableSa(slot, "pingpong")
        }
        val timeout = Runnable { actionsDone(slot, REASON_TIMEOUT) }
        actionTimeouts[slot] = timeout
        handler.postDelayed(timeout, policy.executeInterval * 1000L)
    }

    private fun actionsDone(slot: Int, reason: String) {
        if (!executing[slot]) {
            return
        }
        executing[slot] = false
        actionTimeouts[slot]?.let { handler.removeCallbacks(it) }
        actionTimeouts[slot] = null
        Log.i(TAG, "slot $slot pingpong actions done: $reason")
        if (reason != REASON_TIMEOUT) {
            failedCells[recoveryCells[slot]] = SystemClock.elapsedRealtime()
        }
    }

    companion object {
        private const val REASON_TIMEOUT = "timeout"
        private const val CELL_FAIL_BLOCK_MS = 86400000L
        private const val PREF_COUNT = "pingpong_count_"

        // RegDetectUtils.convertRadioTech2RatNum
        private const val RAT_2G = 2
        private const val RAT_3G = 3
        private const val RAT_4G = 4
        private const val RAT_5G = 5

        private fun ratNum(rilRat: Int) =
            when (rilRat) {
                1,
                2,
                16 -> RAT_2G
                3,
                9,
                10,
                11,
                15,
                17 -> RAT_3G
                4,
                5,
                6 -> 6
                7,
                8,
                12,
                13 -> 7
                14,
                19 -> RAT_4G
                20 -> RAT_5G
                else -> 8
            }

        private fun inService(ss: ServiceState) =
            ss.dataRegState == ServiceState.STATE_IN_SERVICE ||
                ss.voiceRegState == ServiceState.STATE_IN_SERVICE

        private fun isRat(ss: ServiceState, rat: Int) =
            ratNum(ss.rilDataRadioTechnology) == rat || ratNum(ss.rilVoiceRadioTechnology) == rat

        /** No threshold, or a valid value above it. */
        private fun preThreshPassed(value: Int, thresh: Int) =
            thresh == Int.MIN_VALUE || (value != Int.MAX_VALUE && value > thresh)

        private fun cellId(ss: ServiceState) =
            ss.getNetworkRegistrationInfo(
                    NetworkRegistrationInfo.DOMAIN_PS,
                    AccessNetworkConstants.TRANSPORT_TYPE_WWAN,
                )
                ?.cellIdentity
                ?.globalCellId ?: ""
    }
}
