/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.nrmode

import android.content.Context
import android.os.Handler
import android.telephony.ServiceState
import android.telephony.TelephonyManager
import android.telephony.ims.ImsReasonInfo
import android.util.Log
import org.lineageos.nrmode.NrConfig.TAG

/**
 * 2 failed or dropped IMS calls that started on NR within 180 s drop SA. Turned off by
 * Settings.Global nrmode_ims_control 0.
 */
class CallFailControl(
    private val context: Context,
    private val handler: Handler,
    private val manager: NrModeManager,
    private val monitors: Array<SlotMonitor>,
) : SlotMonitor.Listener {
    private val inCall = BooleanArray(manager.slotCount)
    private val saCalls = BooleanArray(manager.slotCount)
    private val counts = IntArray(manager.slotCount)
    private val windows = arrayOfNulls<Runnable>(manager.slotCount)

    /** Decided when the call starts: EPS fallback moves it to LTE before it ends. */
    override fun onCallStateChanged(slot: Int, state: Int) {
        val active = state != TelephonyManager.CALL_STATE_IDLE
        if (active && !inCall[slot]) {
            val monitor = monitors[slot]
            saCalls[slot] =
                monitor.serviceState?.rilDataRadioTechnology ==
                    ServiceState.RIL_RADIO_TECHNOLOGY_NR && !monitor.isImsOnWifi
        }
        inCall[slot] = active
    }

    override fun onImsCallDisconnected(slot: Int, reason: ImsReasonInfo) {
        if (!NrConfig.imsControlEnabled(context) || reason.code in NORMAL_END_CODES) {
            return
        }
        if (!saCalls[slot]) {
            return
        }
        // Android repeats the last cause when a callback is registered again
        saCalls[slot] = false
        counts[slot]++
        Log.i(TAG, "slot $slot SA call failed (${reason.code}), count ${counts[slot]}")
        if (counts[slot] >= THRESHOLD) {
            resetCount(slot)
            Log.i(TAG, "slot $slot disabling SA for call failures")
            manager.disableSa(slot, "call fail")
        } else if (windows[slot] == null) {
            val reset = Runnable {
                windows[slot] = null
                counts[slot] = 0
            }
            windows[slot] = reset
            handler.postDelayed(reset, WINDOW_MS)
        }
    }

    private fun resetCount(slot: Int) {
        windows[slot]?.let { handler.removeCallbacks(it) }
        windows[slot] = null
        counts[slot] = 0
    }

    companion object {
        private const val THRESHOLD = 2
        private const val WINDOW_MS = 180000L

        private val NORMAL_END_CODES =
            setOf(
                ImsReasonInfo.CODE_UNSPECIFIED,
                ImsReasonInfo.CODE_LOCAL_ENDED_BY_CONFERENCE_MERGE,
                ImsReasonInfo.CODE_SIP_BUSY,
                ImsReasonInfo.CODE_USER_TERMINATED,
                ImsReasonInfo.CODE_USER_NOANSWER,
                ImsReasonInfo.CODE_USER_IGNORE,
                ImsReasonInfo.CODE_USER_DECLINE,
                ImsReasonInfo.CODE_USER_TERMINATED_BY_REMOTE,
                ImsReasonInfo.CODE_USER_REJECTED_SESSION_MODIFICATION,
                ImsReasonInfo.CODE_ANSWERED_ELSEWHERE,
                ImsReasonInfo.CODE_CALL_END_CAUSE_CALL_PULL,
                ImsReasonInfo.CODE_REJECTED_ELSEWHERE,
                ImsReasonInfo.CODE_REJECT_ONGOING_CALL_WAITING_DISABLED,
            )
    }
}
