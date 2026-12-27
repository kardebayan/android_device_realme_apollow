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
 * Data on NR with IMS unregistered for 60 s, drop SA. Turned off by Settings.Global
 * nrmode_ims_control 0.
 */
class ImsControl(
    private val context: Context,
    private val handler: Handler,
    private val manager: NrModeManager,
    private val monitors: Array<SlotMonitor>,
) : SlotMonitor.Listener {
    private val checks = arrayOfNulls<Runnable>(manager.slotCount)

    private fun enabled() = NrConfig.imsControlEnabled(context)

    private fun onNr(ss: ServiceState?) =
        ss?.rilDataRadioTechnology == ServiceState.RIL_RADIO_TECHNOLOGY_NR

    private fun arm(slot: Int) {
        cancel(slot)
        val check = Runnable { onCheck(slot) }
        checks[slot] = check
        handler.postDelayed(check, DELAY_MS)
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
        if (newSs.state == ServiceState.STATE_OUT_OF_SERVICE) {
            cancel(slot)
        }
        // Both are the same object on the first report
        if (onNr(newSs) && (!onNr(oldSs) || oldSs === newSs)) {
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
        if (!manager.canControllerSetMode()) {
            Log.d(TAG, "slot $slot IMS backoff refused (call/APM)")
            return
        }
        Log.i(TAG, "slot $slot IMS not registered on NR, disabling SA")
        manager.disableSa(slot, "ims")
    }

    companion object {
        private const val DELAY_MS = 60000L
    }
}
