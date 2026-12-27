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
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import org.lineageos.nrmode.NrConfig.TAG

/**
 * Picks the NR mode of each slot from carrier config and writes it to the modem, like
 * OplusNrModeUpdater: AT+EPRATL first, then AT+E5GOPT. Changes during a call are applied after
 * hangup.
 */
class NrModeManager(
    private val context: Context,
    private val handler: Handler,
    private val monitors: Array<SlotMonitor>,
) : SlotMonitor.Listener {
    fun interface ModeListener {
        fun onNrModeChanged(slot: Int, mode: Int)
    }

    val slotCount = monitors.size

    private val telephonyManager = context.getSystemService(TelephonyManager::class.java)
    private val carrierConfigManager = context.getSystemService(CarrierConfigManager::class.java)
    private val atChannel = AtChannel(slotCount)
    private val modeListeners = mutableListOf<ModeListener>()

    private val subIds = IntArray(slotCount) { SubscriptionManager.INVALID_SUBSCRIPTION_ID }
    private val simStates = IntArray(slotCount) { TelephonyManager.SIM_STATE_UNKNOWN }
    private val loaded = BooleanArray(slotCount)
    private val autoModes = IntArray(slotCount) { -1 }
    private val pendingModes = IntArray(slotCount) { -1 }
    private val retryCounts = IntArray(slotCount)
    private val retries = arrayOfNulls<Runnable>(slotCount)

    private var firstApplyDone = false
    private var settleFallback = false

    var isApm = false
        private set

    private val settleFallbackRunnable = Runnable {
        Log.i(TAG, "SIMs did not settle, applying loaded slots")
        settleFallback = true
        maybeFirstApply()
    }

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    TelephonyManager.ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED -> onDdsChanged()
                    Intent.ACTION_AIRPLANE_MODE_CHANGED ->
                        onAirplaneModeChanged(intent.getBooleanExtra(EXTRA_STATE, false))
                    else -> refreshSims()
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
                addAction(TelephonyManager.ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED)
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

        carrierConfigManager.registerCarrierConfigChangeListener(handler::post) { slot, _, _, _ ->
            onCarrierConfigChanged(slot)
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

    fun getSubId(slot: Int) = subIds[slot]

    fun isInCall() = monitors.any { it.callState != TelephonyManager.CALL_STATE_IDLE }

    fun getDdsSlot(): Int {
        val slot =
            SubscriptionManager.getSlotIndex(SubscriptionManager.getDefaultDataSubscriptionId())
        if (slot in 0 until slotCount) {
            return slot
        }
        return loaded.indexOfFirst { it }.coerceAtLeast(0)
    }

    fun isTestSim(slot: Int) =
        loaded[slot] &&
            telephonyManager.createForSubscriptionId(subIds[slot]).simOperator == NrConfig.TEST_PLMN

    /** Auto mode from carrier config, as OplusNrModeRusCarrierControl.updateForAutoNrMode. */
    fun getTargetMode(slot: Int): Int {
        if (!loaded[slot]) {
            return -1
        }
        val dds = slot == getDdsSlot()
        if (dds && isTestSim(slot)) {
            return NrConfig.MODE_SA_PRE
        }
        val def = NrConfig.defaultAutoMode(dds)
        val key = if (dds) NrConfig.KEY_AUTO_MODE else NrConfig.KEY_AUTO_MODE_SUB
        val mode = carrierConfigManager.getConfigForSubId(subIds[slot], key).getInt(key, def)
        return if (NrConfig.isValidMode(mode)) mode else def
    }

    /** OplusNrModeControlBase.canSetNrMode */
    fun canControllerSetMode(slot: Int) =
        getTargetMode(slot) != NrConfig.MODE_SA_ONLY && !isInCall() && !isApm

    // Mode changes

    fun setNrMode(slot: Int, mode: Int, reason: String) {
        if (reason != REASON_RETRY) {
            cancelRetry(slot)
        }
        if (!NrConfig.isValidMode(mode) || !loaded[slot]) {
            return
        }
        if (isInCall()) {
            Log.i(TAG, "slot $slot in call, mode $mode pending ($reason)")
            pendingModes[slot] = mode
            return
        }
        pendingModes[slot] = -1
        write(slot, mode, reason)
    }

    /** setNrModeMtk: EPRATL then E5GOPT, listeners told only once the modem accepted both. */
    private fun write(slot: Int, mode: Int, reason: String): Future<Boolean> {
        Log.i(TAG, "slot $slot set NR mode $mode ($reason)")
        return atChannel
            .send(
                slot,
                "AT+EPRATL=${NrConfig.ratOrder(mode)}",
                "AT+E5GOPT=${NrConfig.e5gopt(mode)}",
            )
            .whenComplete { ok, _ ->
                handler.post {
                    if (ok == true) {
                        retryCounts[slot] = 0
                        modeListeners.forEach { it.onNrModeChanged(slot, mode) }
                    } else {
                        onWriteFailed(slot, mode)
                    }
                }
            }
    }

    /** Not in stock: retry a failed write a few times, like MotoNrEnabler. */
    private fun onWriteFailed(slot: Int, mode: Int) {
        if (retryCounts[slot] >= MAX_RETRIES) {
            Log.e(TAG, "slot $slot NR mode $mode not applied, giving up")
            retryCounts[slot] = 0
            return
        }
        retryCounts[slot]++
        Log.w(TAG, "slot $slot NR mode $mode not applied, retry ${retryCounts[slot]}/$MAX_RETRIES")
        val retry = Runnable {
            retries[slot] = null
            setNrMode(slot, mode, REASON_RETRY)
        }
        retries[slot] = retry
        handler.postDelayed(retry, RETRY_DELAY_MS)
    }

    private fun cancelRetry(slot: Int) {
        retries[slot]?.let { handler.removeCallbacks(it) }
        retries[slot] = null
        retryCounts[slot] = 0
    }

    /** getNrModeMtk5gOpt: reads the mode back from the modem, -1 if unknown. */
    private fun queryMode(slot: Int, callback: (Int) -> Unit) {
        atChannel
            .query(slot, "AT+E5GOPT?", "+E5GOPT:")
            .thenCombine(atChannel.query(slot, "AT+EPRATL?", "+EPRATL:"), NrConfig::modeOf)
            .whenComplete { mode, _ -> handler.post { callback(mode ?: -1) } }
    }

    /** getNrModeToCheck: rewrite only if the modem mode differs from the target. */
    fun recoveryCheck(slot: Int, reason: String) {
        if (getTargetMode(slot) < 0) {
            return
        }
        queryMode(slot) { current ->
            val target = getTargetMode(slot)
            if (current == target) {
                Log.d(TAG, "slot $slot recovery check ($reason): mode $target unchanged")
            } else if (target >= 0) {
                setNrMode(slot, target, reason)
            }
        }
    }

    /** Stock closeSa / disableSaForPhone: drop the SA bit of the modem mode. */
    fun disableSa(slot: Int, reason: String) {
        if (!loaded[slot]) {
            return
        }
        if (pendingModes[slot] >= 0) {
            pendingModes[slot] = NrConfig.stripSa(pendingModes[slot])
            return
        }
        queryMode(slot) { current ->
            val mode = NrConfig.stripSa(current)
            if (mode != current) {
                setNrMode(slot, mode, reason)
            }
        }
    }

    /** Slots with the DDS slot first. */
    fun slotsDdsFirst(): List<Int> {
        val dds = getDdsSlot()
        return listOf(dds) + (0 until slotCount).filter { it != dds }
    }

    private fun applyAll(reason: String) {
        for (slot in slotsDdsFirst()) {
            if (loaded[slot]) {
                val mode = getTargetMode(slot)
                autoModes[slot] = mode
                setNrMode(slot, mode, reason)
            }
        }
    }

    // Triggers

    private fun refreshSims() {
        var rearm = false
        val imsControl = NrConfig.imsControlEnabled(context)
        for (i in 0 until slotCount) {
            val state = TelephonyManager.getSimStateForSlotIndex(i)
            val subId = SubscriptionManager.getSubscriptionId(i)
            val isLoaded =
                state == TelephonyManager.SIM_STATE_LOADED &&
                    SubscriptionManager.isValidSubscriptionId(subId)
            if (loaded[i] && (!isLoaded || subId != subIds[i])) {
                rearm = true
            }
            if (state != simStates[i] || subId != subIds[i]) {
                Log.d(TAG, "slot $i SIM state $state sub $subId")
            }
            simStates[i] = state
            subIds[i] = subId
            loaded[i] = isLoaded
            monitors[i].bind(
                if (isLoaded) subId else SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                imsControl,
            )
            if (!isLoaded) {
                pendingModes[i] = -1
                autoModes[i] = -1
            }
        }
        if (rearm && firstApplyDone) {
            Log.i(TAG, "SIM changed, waiting for SIMs again")
            firstApplyDone = false
            settleFallback = false
        }
        maybeFirstApply()
    }

    private fun isCarrierConfigReady(slot: Int): Boolean {
        val config =
            carrierConfigManager.getConfigForSubId(
                subIds[slot],
                CarrierConfigManager.KEY_CARRIER_CONFIG_APPLIED_BOOL,
            )
        return CarrierConfigManager.isConfigForIdentifiedCarrier(config)
    }

    /** First apply once every slot is loaded (with its carrier config) or absent. */
    private fun maybeFirstApply() {
        if (firstApplyDone) {
            return
        }
        var any = false
        var waiting = false
        for (i in 0 until slotCount) {
            if (loaded[i] && isCarrierConfigReady(i)) {
                any = true
            } else if (simStates[i] !in SETTLED_ABSENT_STATES) {
                waiting = true
            }
        }
        if (!any) {
            handler.removeCallbacks(settleFallbackRunnable)
            return
        }
        if (waiting && !settleFallback) {
            if (!handler.hasCallbacks(settleFallbackRunnable)) {
                handler.postDelayed(settleFallbackRunnable, SETTLE_FALLBACK_MS)
            }
            return
        }
        handler.removeCallbacks(settleFallbackRunnable)
        firstApplyDone = true
        applyAll("SIM ready")
    }

    private fun onDdsChanged() {
        if (!firstApplyDone) {
            maybeFirstApply()
            return
        }
        applyAll("DDS changed")
    }

    private fun onCarrierConfigChanged(slot: Int) {
        if (slot !in 0 until slotCount) {
            return
        }
        if (!firstApplyDone) {
            refreshSims()
            return
        }
        if (!loaded[slot]) {
            return
        }
        val mode = getTargetMode(slot)
        if (mode != autoModes[slot]) {
            autoModes[slot] = mode
            setNrMode(slot, mode, "carrier config")
        }
    }

    private fun onAirplaneModeChanged(on: Boolean) {
        isApm = on
        if (on) {
            pendingModes.fill(-1)
        }
    }

    override fun onCallStateChanged(slot: Int, state: Int) {
        if (isInCall()) {
            return
        }
        for (i in 0 until slotCount) {
            val mode = pendingModes[i]
            if (mode >= 0) {
                pendingModes[i] = -1
                if (loaded[i]) {
                    write(i, mode, "after call")
                }
            }
        }
    }

    /** onShutDown: put the auto mode back into modem NV before power off. */
    private fun onShutdown() {
        (0 until slotCount).forEach { cancelRetry(it) }
        val writes =
            slotsDdsFirst().filter { loaded[it] }.map { write(it, getTargetMode(it), "shutdown") }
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

        private const val REASON_RETRY = "retry"
        private const val MAX_RETRIES = 3
        private const val RETRY_DELAY_MS = 5000L
        private const val SETTLE_FALLBACK_MS = 60000L
        private const val SHUTDOWN_WAIT_MS = 8000L

        private val SETTLED_ABSENT_STATES =
            setOf(
                TelephonyManager.SIM_STATE_ABSENT,
                TelephonyManager.SIM_STATE_PERM_DISABLED,
                TelephonyManager.SIM_STATE_CARD_IO_ERROR,
                TelephonyManager.SIM_STATE_CARD_RESTRICTED,
            )
    }
}
