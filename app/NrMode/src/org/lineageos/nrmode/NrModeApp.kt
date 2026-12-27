/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.nrmode

import android.app.Application
import android.os.Handler
import android.os.HandlerThread
import android.os.UserHandle
import android.telephony.TelephonyManager
import android.util.Log
import org.lineageos.nrmode.NrConfig.TAG

class NrModeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        if (UserHandle.myUserId() != UserHandle.USER_SYSTEM) {
            return
        }
        val thread = HandlerThread(TAG).apply { start() }
        val handler = Handler(thread.looper)
        handler.post { start(handler) }
    }

    private fun start(handler: Handler) {
        val slots = getSystemService(TelephonyManager::class.java).activeModemCount
        Log.i(TAG, "starting for $slots slots")
        val listeners = mutableListOf<SlotMonitor.Listener>()
        val monitors = Array(slots) { SlotMonitor(this, it, handler::post, listeners) }

        val manager = NrModeManager(this, handler, monitors)
        listeners.add(manager)

        // NrMode controllers
        manager.addModeListener(TimeControl(this, handler, manager))
        listeners.add(TacControl(this, handler, manager, monitors))
        ApmControl(this, handler, manager).start()
        listeners.add(ImsControl(this, handler, manager, monitors))
        listeners.add(CallFailControl(this, handler, manager, monitors))

        // TGS NR/LTE pingpong
        listeners.add(PingpongControl(this, handler, manager).apply { start() })

        manager.start()
    }
}
