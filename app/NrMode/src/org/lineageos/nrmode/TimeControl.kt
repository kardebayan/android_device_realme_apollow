/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.nrmode

import android.os.Handler
import android.util.Log
import org.lineageos.nrmode.NrConfig.TAG

/** Recovery check some time after the mode lost SA. */
class TimeControl(private val handler: Handler, private val manager: NrModeManager) :
    NrModeManager.ModeListener {
    private val timers = arrayOfNulls<Runnable>(manager.slotCount)

    override fun onNrModeChanged(slot: Int, sa: Boolean) {
        if (sa) {
            timers[slot]?.let { handler.removeCallbacks(it) }
            timers[slot] = null
            return
        }
        if (timers[slot] != null) {
            return
        }
        val timer = Runnable {
            timers[slot] = null
            Log.i(TAG, "slot $slot TIME trying SA recovery")
            manager.recoveryCheck(slot, "time")
        }
        timers[slot] = timer
        handler.postDelayed(timer, RECOVER_MS)
    }

    companion object {
        private const val RECOVER_MS = 3600000L
    }
}
