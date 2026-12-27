/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.nrmode

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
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
 * NR SA to LTE switches counted per slot; 6 within 50 s while LTE is good drop SA, as on stock.
 * Recovery is left to the other controllers.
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

    private val queues = Array(slots) { ArrayDeque<Long>() }
    private val lteRsrps = IntArray(slots) { Int.MAX_VALUE }
    private val lteSnrs = IntArray(slots) { Int.MAX_VALUE }
    private val lastExecutes = LongArray(slots)
    private val executeCounts = IntArray(slots) { prefs.getInt(PREF_COUNT + it, 0) }
    private val recoveryCells = arrayOfNulls<String>(slots)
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

    private fun detectAllowed(slot: Int) =
        NrConfig.pingpongEnabled(context) &&
            manager.canControllerSetMode() &&
            manager.isLoaded(slot) &&
            executeCounts.sum() < MAX_PER_DAY

    override fun onCallStateChanged(slot: Int, state: Int) {
        if (state != TelephonyManager.CALL_STATE_IDLE) {
            queues.forEach { it.clear() }
        }
    }

    override fun onSignalStrengthsChanged(slot: Int, signal: SignalStrength) {
        val lte =
            signal.getCellSignalStrengths(CellSignalStrengthLte::class.java).firstOrNull() ?: return
        // Last valid values, the phone may be on NR now
        if (lte.rsrp != Int.MAX_VALUE) {
            lteRsrps[slot] = lte.rsrp
        }
        if (lte.rssnr != Int.MAX_VALUE) {
            lteSnrs[slot] = lte.rssnr
        }
    }

    override fun onServiceStateChanged(slot: Int, oldSs: ServiceState, newSs: ServiceState) {
        if (!detectAllowed(slot)) {
            return
        }
        if (isPingpong(slot, oldSs, newSs)) {
            Log.i(TAG, "slot $slot NR/LTE pingpong detected")
            onDetected(slot, newSs)
        }
        if (actionTimeouts[slot] != null && (isNr(newSs) || !isLte(newSs))) {
            // SA backoff did not hold this cell, leave it alone for a while
            failedCells[recoveryCells[slot] ?: ""] = SystemClock.elapsedRealtime()
            actionDone(slot)
        }
    }

    private fun isPingpong(slot: Int, oldSs: ServiceState, newSs: ServiceState): Boolean {
        val queue = queues[slot]
        if (isNr(oldSs) && isLte(newSs)) {
            val now = SystemClock.elapsedRealtime()
            queue.addLast(now)
            Log.d(TAG, "slot $slot NR->LTE count ${queue.size}")
            if (queue.size < COUNT) {
                return false
            }
            if (now - queue.removeFirst() <= WINDOW_MS) {
                queue.clear()
                return true
            }
        } else if (!isNr(newSs) && !isLte(newSs)) {
            queue.clear()
        }
        return false
    }

    private fun onDetected(slot: Int, ss: ServiceState) {
        if (lteRsrps[slot] !in MIN_LTE_RSRP..<Int.MAX_VALUE) {
            Log.d(TAG, "slot $slot pingpong: LTE RSRP ${lteRsrps[slot]} too low")
            return
        }
        if (lteSnrs[slot] !in MIN_LTE_SNR..<Int.MAX_VALUE) {
            Log.d(TAG, "slot $slot pingpong: LTE SNR ${lteSnrs[slot]} too low")
            return
        }
        val cell = cellId(ss)
        val now = SystemClock.elapsedRealtime()
        failedCells.values.removeAll { now - it >= CELL_FAIL_BLOCK_MS }
        if (cell in failedCells) {
            Log.d(TAG, "slot $slot pingpong: cell $cell failed recently")
            return
        }
        if (lastExecutes[slot] != 0L && now - lastExecutes[slot] < MIN_INTERVAL_MS) {
            Log.d(TAG, "slot $slot pingpong: last action too recent")
            return
        }
        lastExecutes[slot] = now
        recoveryCells[slot] = cell
        setExecuteCount(slot, executeCounts[slot] + 1)
        manager.disableSa(slot, "pingpong")
        val timeout = Runnable { actionDone(slot) }
        actionTimeouts[slot] = timeout
        handler.postDelayed(timeout, ACTION_WINDOW_MS)
    }

    private fun actionDone(slot: Int) {
        actionTimeouts[slot]?.let { handler.removeCallbacks(it) }
        actionTimeouts[slot] = null
    }

    companion object {
        private const val COUNT = 6
        private const val WINDOW_MS = 50000L
        private const val MAX_PER_DAY = 2
        private const val MIN_INTERVAL_MS = 1800000L
        private const val MIN_LTE_RSRP = -99
        private const val MIN_LTE_SNR = 4
        private const val ACTION_WINDOW_MS = 20000L
        private const val CELL_FAIL_BLOCK_MS = 86400000L
        private const val PREF_COUNT = "pingpong_count_"

        private fun isNr(ss: ServiceState) = isRat(ss, ServiceState.RIL_RADIO_TECHNOLOGY_NR)

        private fun isLte(ss: ServiceState) =
            isRat(ss, ServiceState.RIL_RADIO_TECHNOLOGY_LTE) ||
                isRat(ss, ServiceState.RIL_RADIO_TECHNOLOGY_LTE_CA)

        private fun isRat(ss: ServiceState, rat: Int) =
            (ss.dataRegState == ServiceState.STATE_IN_SERVICE ||
                ss.voiceRegState == ServiceState.STATE_IN_SERVICE) &&
                (ss.rilDataRadioTechnology == rat || ss.rilVoiceRadioTechnology == rat)

        private fun cellId(ss: ServiceState) =
            ss.getNetworkRegistrationInfo(
                    NetworkRegistrationInfo.DOMAIN_PS,
                    AccessNetworkConstants.TRANSPORT_TYPE_WWAN,
                )
                ?.cellIdentity
                ?.globalCellId ?: ""
    }
}
