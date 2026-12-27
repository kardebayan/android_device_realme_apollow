/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.nrmode

import android.content.Context
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.telephony.ims.ProvisioningManager
import android.telephony.ims.stub.ImsConfigImplBase
import android.util.Log
import org.lineageos.nrmode.NrConfig.TAG

/** Passes Android's VoNR setting to the IMS service, the radio HAL has no command for it. */
class VonrControl(private val context: Context, slots: Int) : SlotMonitor.Listener {
    private val telephonyManager = context.getSystemService(TelephonyManager::class.java)
    private val last = arrayOfNulls<Boolean>(slots)

    override fun onImsRegistrationChanged(slot: Int, registered: Boolean) {
        if (registered) {
            update(slot, force = true)
        }
    }

    fun update(slot: Int, force: Boolean = false) {
        val subId = SubscriptionManager.getSubscriptionId(slot)
        if (!SubscriptionManager.isValidSubscriptionId(subId)) {
            last[slot] = null
            return
        }
        runCatching {
                val enabled = telephonyManager.createForSubscriptionId(subId).isVoNrEnabled
                if (enabled == last[slot] && !force) {
                    return
                }
                val provisioning = ProvisioningManager.createForSubscriptionId(subId)
                // Unset means on
                if ((provisioning.getProvisioningIntValue(KEY_VONR) != 0) != enabled) {
                    val result =
                        provisioning.setProvisioningIntValue(KEY_VONR, if (enabled) 1 else 0)
                    Log.i(TAG, "slot $slot set VoNR $enabled, result $result")
                    if (result != ImsConfigImplBase.CONFIG_RESULT_SUCCESS) {
                        // IMS service not up yet, retried on the next change
                        return
                    }
                }
                last[slot] = enabled
            }
            .onFailure { Log.w(TAG, "slot $slot failed to set VoNR", it) }
    }

    companion object {
        // MtkImsConstants IMS_CONFIG_VONR_SETTING_ENABLED
        private const val KEY_VONR = 1004
    }
}
