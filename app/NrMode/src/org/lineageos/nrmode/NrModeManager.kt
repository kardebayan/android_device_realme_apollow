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
import android.provider.Settings
import android.provider.Settings.Global.AIRPLANE_MODE_ON
import android.telephony.CarrierConfigManager
import android.telephony.CarrierConfigManager.CARRIER_NR_AVAILABILITY_SA
import android.telephony.CarrierConfigManager.KEY_CARRIER_CONFIG_APPLIED_BOOL
import android.telephony.CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import org.lineageos.nrmode.NrConfig.TAG

/**
 * Turns NR SA on or off in the modem of each slot, as its carrier allows. The radio HAL is too old
 * for Android to do it. Changes during a call are applied after hangup.
 */
class NrModeManager(
    private val context: Context,
    private val handler: Handler,
    private val monitors: Array<SlotMonitor>,
    private val vonrControl: VonrControl,
) : SlotMonitor.Listener {
    fun interface ModeListener {
        fun onNrModeChanged(slot: Int, sa: Boolean)
    }

    val slotCount = monitors.size

    private val carrierConfigManager = context.getSystemService(CarrierConfigManager::class.java)
    private val atChannel = AtChannel(slotCount)
    private val modeListeners = mutableListOf<ModeListener>()

    private val subIds = IntArray(slotCount) { SubscriptionManager.INVALID_SUBSCRIPTION_ID }
    private val loaded = BooleanArray(slotCount)
    private val carrierModes = arrayOfNulls<Boolean>(slotCount)
    private val pendingModes = arrayOfNulls<Boolean>(slotCount)
    private val retryCounts = IntArray(slotCount)
    private val retries = arrayOfNulls<Runnable>(slotCount)

    private val apmCheck = Runnable { repeat(slotCount) { recoveryCheck(it, "apm") } }

    var isApm = false
        private set

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_AIRPLANE_MODE_CHANGED) {
                    onAirplaneModeChanged(intent.getBooleanExtra(EXTRA_STATE, false))
                } else {
                    refreshSims()
                }
            }
        }

    private val shutdownReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val result = goAsync()
                handler.post {
                    onShutdown()
                    result.finish()
                }
            }
        }

    fun addModeListener(listener: ModeListener) {
        modeListeners.add(listener)
    }

    fun start() {
        isApm = Settings.Global.getInt(context.contentResolver, AIRPLANE_MODE_ON, 0) != 0

        val filter =
            IntentFilter().apply {
                addAction(TelephonyManager.ACTION_SIM_CARD_STATE_CHANGED)
                addAction(TelephonyManager.ACTION_SIM_APPLICATION_STATE_CHANGED)
                addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            }
        context.registerReceiver(receiver, filter, null, handler, Context.RECEIVER_EXPORTED)
        context.registerReceiver(
            shutdownReceiver,
            IntentFilter(Intent.ACTION_SHUTDOWN),
            null,
            null,
            Context.RECEIVER_EXPORTED,
        )

        carrierConfigManager.registerCarrierConfigChangeListener(handler::post) { _, _, _, _ ->
            refreshSims()
        }

        context
            .getSystemService(SubscriptionManager::class.java)
            .addOnSubscriptionsChangedListener(
                handler::post,
                object : SubscriptionManager.OnSubscriptionsChangedListener() {
                    override fun onSubscriptionsChanged() = refreshSims()
                },
            )

        refreshSims()
    }

    // State queries

    fun isLoaded(slot: Int) = loaded[slot]

    fun isInCall() = monitors.any { it.callState != TelephonyManager.CALL_STATE_IDLE }

    fun canControllerSetMode() = !isInCall() && !isApm

    /** Whether the carrier allows SA, null until the SIM and its carrier config are loaded. */
    private fun isSaAllowed(slot: Int): Boolean? {
        if (!loaded[slot]) {
            return null
        }
        val config =
            carrierConfigManager.getConfigForSubId(
                subIds[slot],
                KEY_CARRIER_CONFIG_APPLIED_BOOL,
                KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY,
            )
        if (!CarrierConfigManager.isConfigForIdentifiedCarrier(config)) {
            return null
        }
        return config
            .getIntArray(KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY)
            ?.contains(CARRIER_NR_AVAILABILITY_SA) == true
    }

    // Mode changes

    private fun setSa(slot: Int, sa: Boolean, reason: String) {
        if (reason != REASON_RETRY) {
            cancelRetry(slot)
        }
        if (!loaded[slot]) {
            return
        }
        if (isInCall()) {
            Log.i(TAG, "slot $slot in call, SA $sa pending ($reason)")
            pendingModes[slot] = sa
            return
        }
        pendingModes[slot] = null
        write(slot, sa, reason)
    }

    /** Search order, then NR mode; listeners told only once the modem accepted both. */
    private fun write(slot: Int, sa: Boolean, reason: String): Future<Boolean> {
        Log.i(TAG, "slot $slot set SA $sa ($reason)")
        return atChannel
            .send(
                slot,
                "AT+EPRATL=${if (sa) RAT_ORDER_SA else RAT_ORDER_NSA}",
                "AT+E5GOPT=${if (sa) "$E5GOPT_SA,1" else E5GOPT_NSA}",
            )
            .whenComplete { ok, _ ->
                handler.post {
                    if (ok == true) {
                        retryCounts[slot] = 0
                        modeListeners.forEach { it.onNrModeChanged(slot, sa) }
                    } else {
                        onWriteFailed(slot, sa)
                    }
                }
            }
    }

    private fun onWriteFailed(slot: Int, sa: Boolean) {
        if (retryCounts[slot] >= MAX_RETRIES) {
            Log.e(TAG, "slot $slot SA $sa not applied, giving up")
            retryCounts[slot] = 0
            return
        }
        retryCounts[slot]++
        Log.w(TAG, "slot $slot SA $sa not applied, retry ${retryCounts[slot]}/$MAX_RETRIES")
        val retry = Runnable {
            retries[slot] = null
            setSa(slot, sa, REASON_RETRY)
        }
        retries[slot] = retry
        handler.postDelayed(retry, RETRY_DELAY_MS)
    }

    private fun cancelRetry(slot: Int) {
        retries[slot]?.let { handler.removeCallbacks(it) }
        retries[slot] = null
        retryCounts[slot] = 0
    }

    /** Puts the carrier's mode back if the modem has another one. */
    fun recoveryCheck(slot: Int, reason: String) {
        if (!loaded[slot]) {
            return
        }
        atChannel
            .query(slot, "AT+E5GOPT?", "+E5GOPT:")
            .thenCombine(atChannel.query(slot, "AT+EPRATL?", "+EPRATL:"), ::readMode)
            .whenComplete { current, _ ->
                handler.post {
                    val sa = isSaAllowed(slot)
                    if (current == sa) {
                        Log.d(TAG, "slot $slot recovery check ($reason): SA $sa unchanged")
                    } else if (sa != null) {
                        setSa(slot, sa, reason)
                    }
                }
            }
    }

    /** True for SA, false for NSA, null for anything else. */
    private fun readMode(e5gopt: String?, ratOrder: String?) =
        when (e5gopt?.substringBefore(',')?.trim()) {
            E5GOPT_SA -> if (ratOrder == RAT_ORDER_SA) true else null
            E5GOPT_NSA -> false
            else -> null
        }

    /** Backoff to NSA until the next recovery check. */
    fun disableSa(slot: Int, reason: String) = setSa(slot, false, reason)

    // Triggers

    private fun refreshSims() {
        for (i in 0 until slotCount) {
            val subId = SubscriptionManager.getSubscriptionId(i)
            val isLoaded =
                TelephonyManager.getSimStateForSlotIndex(i) == TelephonyManager.SIM_STATE_LOADED &&
                    SubscriptionManager.isValidSubscriptionId(subId)
            if (isLoaded != loaded[i] || subId != subIds[i]) {
                Log.d(TAG, "slot $i sub $subId loaded $isLoaded")
                loaded[i] = isLoaded
                subIds[i] = subId
                carrierModes[i] = null
                pendingModes[i] = null
                cancelRetry(i)
            }
            monitors[i].bind(if (isLoaded) subId else SubscriptionManager.INVALID_SUBSCRIPTION_ID)
            vonrControl.update(i)
            val sa = isSaAllowed(i)
            if (sa != null && sa != carrierModes[i]) {
                carrierModes[i] = sa
                setSa(i, sa, "carrier config")
            }
        }
    }

    private fun onAirplaneModeChanged(on: Boolean) {
        isApm = on
        handler.removeCallbacks(apmCheck)
        if (on) {
            pendingModes.fill(null)
            handler.postDelayed(apmCheck, APM_DELAY_MS)
        }
    }

    override fun onCallStateChanged(slot: Int, state: Int) {
        if (isInCall()) {
            return
        }
        for (i in 0 until slotCount) {
            pendingModes[i]?.let { setSa(i, it, "after call") }
        }
    }

    /** Undoes a backoff before power off, the modem keeps the mode. */
    private fun onShutdown() {
        val writes =
            (0 until slotCount).mapNotNull { slot ->
                cancelRetry(slot)
                isSaAllowed(slot)?.let { write(slot, it, "shutdown") }
            }
        val deadline = SystemClock.elapsedRealtime() + SHUTDOWN_WAIT_MS
        for (future in writes) {
            try {
                future.get(
                    (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0),
                    TimeUnit.MILLISECONDS,
                )
            } catch (e: Exception) {
                Log.w(TAG, "shutdown write not finished", e)
            }
        }
    }

    companion object {
        const val PREFS_NAME = "nrmode"
        const val EXTRA_STATE = "state"

        private const val E5GOPT_SA = "7"
        private const val E5GOPT_NSA = "5"
        private const val RAT_ORDER_SA = "4,128,4,2,1"
        private const val RAT_ORDER_NSA = "4,4,2,1,128"

        private const val APM_DELAY_MS = 1000L
        private const val REASON_RETRY = "retry"
        private const val MAX_RETRIES = 3
        private const val RETRY_DELAY_MS = 5000L
        private const val SHUTDOWN_WAIT_MS = 8000L
    }
}
