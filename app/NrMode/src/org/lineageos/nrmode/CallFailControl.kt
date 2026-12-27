/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.nrmode

import android.content.Context
import android.os.Handler
import android.telephony.CarrierConfigManager
import android.telephony.ims.ImsReasonInfo
import android.util.Log
import org.lineageos.nrmode.NrConfig.TAG

/**
 * NHS DamilaVonrCallBacKOffController SA part: 2 failed or dropped IMS calls on NR within 180 s
 * drop SA, recovery check after 2 h. Off unless Settings.Global nrmode_ims_control is 1.
 */
class CallFailControl(
    private val context: Context,
    private val handler: Handler,
    private val manager: NrModeManager,
    private val monitors: Array<SlotMonitor>,
) : SlotMonitor.Listener {
    private val carrierConfigManager = context.getSystemService(CarrierConfigManager::class.java)
    private val counts = IntArray(manager.slotCount)
    private val windows = arrayOfNulls<Runnable>(manager.slotCount)
    private val recoveries = arrayOfNulls<Runnable>(manager.slotCount)

    override fun onImsCallDisconnected(slot: Int, reason: ImsReasonInfo) {
        if (!NrConfig.imsControlEnabled(context) || reason.code in NORMAL_END_CODES) {
            return
        }
        if (monitors[slot].serviceState?.rilDataRadioTechnology != NrConfig.RIL_RAT_NR) {
            return
        }
        val config =
            carrierConfigManager.getConfigForSubId(
                manager.getSubId(slot),
                NrConfig.KEY_SA_CALL_BACKOFF,
                NrConfig.KEY_SA_CALL_FAIL_THRESHOLD,
                NrConfig.KEY_SA_CALL_FAIL_TIMER,
            )
        if (!config.getBoolean(NrConfig.KEY_SA_CALL_BACKOFF, true)) {
            return
        }
        val threshold = config.getInt(NrConfig.KEY_SA_CALL_FAIL_THRESHOLD, 2)
        val window = config.getLong(NrConfig.KEY_SA_CALL_FAIL_TIMER, 180000L)
        counts[slot]++
        Log.i(TAG, "slot $slot SA call failed (${reason.code}), count ${counts[slot]}")
        if (counts[slot] >= threshold) {
            resetCount(slot)
            Log.i(TAG, "slot $slot disabling SA for call failures")
            manager.disableSa(slot, "call fail")
            recoveries[slot]?.let { handler.removeCallbacks(it) }
            val recovery = Runnable {
                recoveries[slot] = null
                manager.recoveryCheck(slot, "call fail recovery")
            }
            recoveries[slot] = recovery
            handler.postDelayed(recovery, NrConfig.callFailRecoverTime(context))
        } else if (windows[slot] == null) {
            val reset = Runnable {
                windows[slot] = null
                counts[slot] = 0
            }
            windows[slot] = reset
            handler.postDelayed(reset, window)
        }
    }

    private fun resetCount(slot: Int) {
        windows[slot]?.let { handler.removeCallbacks(it) }
        windows[slot] = null
        counts[slot] = 0
    }

    companion object {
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
