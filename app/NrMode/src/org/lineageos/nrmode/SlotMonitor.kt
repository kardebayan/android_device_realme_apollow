/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.nrmode

import android.content.Context
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.telephony.ims.ImsException
import android.telephony.ims.ImsManager
import android.telephony.ims.ImsMmTelManager
import android.telephony.ims.ImsReasonInfo
import android.telephony.ims.RegistrationManager
import android.util.Log
import java.util.concurrent.Executor
import org.lineageos.nrmode.NrConfig.TAG

/** Telephony and IMS state of one slot, passed on to the controllers. */
class SlotMonitor(
    private val context: Context,
    private val slot: Int,
    private val executor: Executor,
    private val listeners: List<Listener>,
) :
    TelephonyCallback(),
    TelephonyCallback.ServiceStateListener,
    TelephonyCallback.SignalStrengthsListener,
    TelephonyCallback.CallStateListener,
    TelephonyCallback.ImsCallDisconnectCauseListener {

    interface Listener {
        fun onServiceStateChanged(slot: Int, oldSs: ServiceState, newSs: ServiceState) {}

        fun onSignalStrengthsChanged(slot: Int, signal: SignalStrength) {}

        fun onCallStateChanged(slot: Int, state: Int) {}

        fun onImsRegistrationChanged(slot: Int, registered: Boolean) {}

        fun onImsCallDisconnected(slot: Int, reason: ImsReasonInfo) {}
    }

    private var subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID
    private var telephonyManager: TelephonyManager? = null
    private var mmTelManager: ImsMmTelManager? = null

    var serviceState: ServiceState? = null
        private set

    var callState = TelephonyManager.CALL_STATE_IDLE
        private set

    var isImsRegistered = false
        private set

    private val imsCallback =
        object : RegistrationManager.RegistrationCallback() {
            override fun onRegistered(transportType: Int) = setImsRegistered(true)

            override fun onUnregistered(info: ImsReasonInfo) = setImsRegistered(false)
        }

    fun bind(subId: Int, ims: Boolean) {
        if (subId == this.subId) {
            if (ims) {
                registerIms()
            }
            return
        }
        unbind()
        this.subId = subId
        if (!SubscriptionManager.isValidSubscriptionId(subId)) {
            return
        }
        telephonyManager =
            context.getSystemService(TelephonyManager::class.java).createForSubscriptionId(subId)
        try {
            telephonyManager?.registerTelephonyCallback(executor, this)
        } catch (e: SecurityException) {
            Log.e(TAG, "slot $slot failed to register telephony callback", e)
        }
        if (ims) {
            registerIms()
        }
    }

    private fun unbind() {
        telephonyManager?.unregisterTelephonyCallback(this)
        telephonyManager = null
        unregisterIms()
        subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID
        serviceState = null
        if (callState != TelephonyManager.CALL_STATE_IDLE) {
            onCallStateChanged(TelephonyManager.CALL_STATE_IDLE)
        }
    }

    /** IMS may come up later than the subscription; retried on each service state change. */
    fun registerIms() {
        if (mmTelManager != null || !SubscriptionManager.isValidSubscriptionId(subId)) {
            return
        }
        try {
            val manager = context.getSystemService(ImsManager::class.java).getImsMmTelManager(subId)
            manager.registerImsRegistrationCallback(executor, imsCallback)
            mmTelManager = manager
        } catch (e: ImsException) {
            Log.d(TAG, "slot $slot IMS not available yet: ${e.message}")
        } catch (e: IllegalArgumentException) {
            Log.d(TAG, "slot $slot IMS not available yet: ${e.message}")
        }
    }

    private fun unregisterIms() {
        runCatching { mmTelManager?.unregisterImsRegistrationCallback(imsCallback) }
        mmTelManager = null
        setImsRegistered(false)
    }

    private fun setImsRegistered(registered: Boolean) {
        if (isImsRegistered == registered) {
            return
        }
        isImsRegistered = registered
        Log.d(TAG, "slot $slot IMS registered $registered")
        listeners.forEach { it.onImsRegistrationChanged(slot, registered) }
    }

    override fun onServiceStateChanged(serviceState: ServiceState) {
        val old = this.serviceState ?: serviceState
        this.serviceState = serviceState
        listeners.forEach { it.onServiceStateChanged(slot, old, serviceState) }
    }

    override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
        listeners.forEach { it.onSignalStrengthsChanged(slot, signalStrength) }
    }

    override fun onCallStateChanged(state: Int) {
        callState = state
        listeners.forEach { it.onCallStateChanged(slot, state) }
    }

    override fun onImsCallDisconnectCauseChanged(imsReasonInfo: ImsReasonInfo) {
        listeners.forEach { it.onImsCallDisconnected(slot, imsReasonInfo) }
    }
}
