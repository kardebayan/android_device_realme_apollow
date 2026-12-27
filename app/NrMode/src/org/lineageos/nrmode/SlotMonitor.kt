/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.nrmode

import android.content.Context
import android.telephony.AccessNetworkConstants.TRANSPORT_TYPE_WLAN
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.telephony.ims.ImsManager
import android.telephony.ims.ImsMmTelManager
import android.telephony.ims.ImsReasonInfo
import android.telephony.ims.ImsStateCallback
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

    var isImsOnWifi = false
        private set

    private val imsCallback =
        object : RegistrationManager.RegistrationCallback() {
            override fun onRegistered(transportType: Int) {
                isImsOnWifi = transportType == TRANSPORT_TYPE_WLAN
                setImsRegistered(true)
            }

            override fun onUnregistered(info: ImsReasonInfo) = setImsRegistered(false)
        }

    /** Telephony drops the registration callback when the IMS service goes away. */
    private val imsStateCallback =
        object : ImsStateCallback() {
            override fun onAvailable() {
                runCatching { mmTelManager?.registerImsRegistrationCallback(executor, imsCallback) }
                    .onFailure {
                        Log.w(TAG, "slot $slot failed to register IMS callback", it)
                        unregisterIms()
                    }
            }

            override fun onUnavailable(reason: Int) {}

            override fun onError() {
                mmTelManager = null
            }
        }

    fun bind(subId: Int) {
        if (subId == this.subId) {
            return
        }
        unbind()
        this.subId = subId
        if (!SubscriptionManager.isValidSubscriptionId(subId)) {
            return
        }
        telephonyManager =
            context.getSystemService(TelephonyManager::class.java).createForSubscriptionId(subId)
        telephonyManager?.registerTelephonyCallback(executor, this)
        registerIms()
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

    /** Follows the IMS service; retried on each service state change if telephony refused. */
    private fun registerIms() {
        if (mmTelManager != null) {
            return
        }
        runCatching {
                val manager =
                    context.getSystemService(ImsManager::class.java).getImsMmTelManager(subId)
                manager.registerImsStateCallback(executor, imsStateCallback)
                mmTelManager = manager
            }
            .onFailure { Log.d(TAG, "slot $slot IMS not available yet: ${it.message}") }
    }

    private fun unregisterIms() {
        runCatching { mmTelManager?.unregisterImsStateCallback(imsStateCallback) }
        runCatching { mmTelManager?.unregisterImsRegistrationCallback(imsCallback) }
        mmTelManager = null
        isImsRegistered = false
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
        registerIms()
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
