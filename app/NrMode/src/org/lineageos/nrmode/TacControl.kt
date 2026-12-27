/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.nrmode

import android.content.Context
import android.os.Handler
import android.telephony.AccessNetworkConstants
import android.telephony.CellIdentityLte
import android.telephony.NetworkRegistrationInfo
import android.telephony.ServiceState
import android.util.Log
import org.lineageos.nrmode.NrConfig.TAG

/**
 * OplusNrModeTacControl: when the LTE tracking area changes and the phone is still in it after the
 * timer (10, 20, 30 min cycle), run the recovery check.
 */
class TacControl(
    private val context: Context,
    private val handler: Handler,
    private val manager: NrModeManager,
    private val monitors: Array<SlotMonitor>,
) : SlotMonitor.Listener {
    private val lastTacs = IntArray(manager.slotCount) { -1 }
    private val counts = IntArray(manager.slotCount)
    private val timers = LongArray(manager.slotCount) { NrConfig.tacTimer(context) }
    private val checks = arrayOfNulls<Runnable>(manager.slotCount)

    override fun onServiceStateChanged(slot: Int, oldSs: ServiceState, newSs: ServiceState) {
        val tac = lteTac(newSs)
        if (lastTacs[slot] == -1 && tac != -1) {
            lastTacs[slot] = tac
        }
        if (tac == -1 || tac == lastTacs[slot]) {
            return
        }
        lastTacs[slot] = tac
        checks[slot]?.let { handler.removeCallbacks(it) }
        val check = Runnable { onCheckTac(slot, tac) }
        checks[slot] = check
        Log.d(TAG, "slot $slot TAC changed to $tac, check in ${timers[slot] / 60000} min")
        handler.postDelayed(check, timers[slot])
    }

    private fun onCheckTac(slot: Int, tac: Int) {
        checks[slot] = null
        if (lteTac(monitors[slot].serviceState) != tac) {
            return
        }
        Log.i(TAG, "slot $slot TAC trying SA recovery")
        manager.recoveryCheck(slot, "tac")
        counts[slot] = (counts[slot] + 1) % 3
        timers[slot] = NrConfig.tacTimer(context) * (counts[slot] + 1)
    }

    private fun lteTac(ss: ServiceState?): Int {
        val cellIdentity =
            ss?.getNetworkRegistrationInfo(
                    NetworkRegistrationInfo.DOMAIN_CS,
                    AccessNetworkConstants.TRANSPORT_TYPE_WWAN,
                )
                ?.cellIdentity as? CellIdentityLte ?: return -1
        return cellIdentity.tac.takeIf { it != Int.MAX_VALUE } ?: -1
    }
}
