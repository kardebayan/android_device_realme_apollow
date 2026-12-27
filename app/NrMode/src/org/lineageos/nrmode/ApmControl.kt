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
import android.util.Log
import org.lineageos.nrmode.NrConfig.TAG

/** OplusNrModeApmControl: recovery check shortly after airplane mode turns on. */
class ApmControl(
    private val context: Context,
    private val handler: Handler,
    private val manager: NrModeManager,
) : BroadcastReceiver() {
    private val check = Runnable {
        Log.i(TAG, "APM trying SA recovery")
        manager.slotsDdsFirst().forEach { manager.recoveryCheck(it, "apm") }
    }

    fun start() {
        context.registerReceiver(
            this,
            IntentFilter(Intent.ACTION_AIRPLANE_MODE_CHANGED),
            null,
            handler,
            Context.RECEIVER_EXPORTED,
        )
    }

    override fun onReceive(context: Context, intent: Intent) {
        handler.removeCallbacks(check)
        if (intent.getBooleanExtra(NrModeManager.EXTRA_STATE, false)) {
            handler.postDelayed(check, NrConfig.apmDelay(context))
        }
    }
}
