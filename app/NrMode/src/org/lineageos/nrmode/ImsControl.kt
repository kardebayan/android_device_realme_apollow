/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.nrmode

import android.content.Context
import android.os.Handler
import android.telephony.ServiceState
import android.util.Log
import org.lineageos.nrmode.NrConfig.TAG

/**
 * OplusNrModeImsControl: data on NR with IMS unregistered for 60 s, drop SA. Off unless
 * Settings.Global nrmode_ims_control is 1.
 */
class ImsControl(
    private val context: Context,
    private val handler: Handler,
    private val manager: NrModeManager,
    private val monitors: Array<SlotMonitor>,
) : SlotMonitor.Listener {
    private val checks = arrayOfNulls<Runnable>(manager.slotCount)

    private fun enabled() = NrConfig.imsControlEnabled(context)

    private fun onNr(ss: ServiceState?) = ss?.rilDataRadioTechnology == NrConfig.RIL_RAT_NR

    private fun arm(slot: Int) {
        cancel(slot)
        val check = Runnable { onCheck(slot) }
        checks[slot] = check
        handler.postDelayed(check, NrConfig.imsTime(context))
    }

    private fun cancel(slot: Int) {
        checks[slot]?.let { handler.removeCallbacks(it) }
        checks[slot] = null
    }

    override fun onServiceStateChanged(slot: Int, oldSs: ServiceState, newSs: ServiceState) {
        if (!enabled()) {
            cancel(slot)
            return
        }
        monitors[slot].registerIms()
        if (newSs.state == ServiceState.STATE_OUT_OF_SERVICE) {
            cancel(slot)
        }
        if (!onNr(oldSs) && onNr(newSs)) {
            if (!monitors[slot].isImsRegistered) {
                Log.d(TAG, "slot $slot on NR without IMS")
                arm(slot)
            }
        } else if (!onNr(newSs)) {
            cancel(slot)
        }
    }

    override fun onImsRegistrationChanged(slot: Int, registered: Boolean) {
        if (registered) {
            cancel(slot)
        } else if (enabled() && onNr(monitors[slot].serviceState)) {
            arm(slot)
        }
    }

    private fun onCheck(slot: Int) {
        checks[slot] = null
        if (!enabled()) {
            return
        }
        if (!manager.canControllerSetMode(slot)) {
            Log.d(TAG, "slot $slot IMS backoff refused (call/APM)")
            return
        }
        Log.i(TAG, "slot $slot IMS not registered on NR, disabling SA")
        manager.disableSa(slot, "ims")
    }
}
