/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.nrmode

import android.os.HwBinder
import android.os.HwParcel
import android.os.IBinder
import android.os.IHwBinder
import android.os.IHwInterface
import android.os.RemoteException
import android.util.Log
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.lineageos.nrmode.NrConfig.TAG

/**
 * Sends AT commands to the modem of a slot through rild's OEM_HOOK_STRINGS request on
 * IMtkRadioEx@3.0/mtkSlotN, like stock MtkRIL.invokeOemRilRequestStrings.
 */
class AtChannel(slots: Int) {
    private data class Response(val error: Int, val data: List<String>)

    private val lock = Any()
    private val modemBinders = arrayOfNulls<IHwBinder>(slots)
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "NrModeAt") }
    private val nextSerial = AtomicInteger(1)
    private val pendingRequests = ConcurrentHashMap<Int, CompletableFuture<Response>>()

    private inner class ResponseStub(private val slot: Int) : HwBinder() {
        override fun onTransact(code: Int, request: HwParcel, reply: HwParcel?, flags: Int) {
            if (code != TRANSACTION_SEND_REQUEST_STRINGS_RESPONSE) {
                return
            }
            request.enforceInterface(RESPONSE_DESCRIPTOR)
            // RadioResponseInfo: type, serial, error
            val info = request.readBuffer(RADIO_RESPONSE_INFO_SIZE)
            val type = info.getInt32(0)
            val serial = info.getInt32(4)
            val error = info.getInt32(8)
            val data = request.readStringVector()
            if (type == RESPONSE_SOLICITED_ACK_EXP) {
                sendResponseAcknowledgement(slot)
            }
            pendingRequests.remove(serial)?.complete(Response(error, data))
        }

        override fun queryLocalInterface(descriptor: String): IHwInterface? = null

        override fun linkToDeath(recipient: IHwBinder.DeathRecipient, cookie: Long) = true

        override fun unlinkToDeath(recipient: IHwBinder.DeathRecipient) = true
    }

    /** Sends the commands in order, stopping at the first one that fails. */
    fun send(slot: Int, vararg cmds: String): CompletableFuture<Boolean> =
        CompletableFuture.supplyAsync(
            { cmds.all { executeAtCommand(slot, it, "") != null } },
            executor,
        )

    /** Value of the first reply line starting with prefix, or null. */
    fun query(slot: Int, cmd: String, prefix: String): CompletableFuture<String?> =
        CompletableFuture.supplyAsync(
            { executeAtCommand(slot, cmd, prefix)?.firstOrNull()?.removePrefix(prefix)?.trim() },
            executor,
        )

    private fun getModemBinder(slot: Int): IHwBinder? {
        synchronized(lock) {
            modemBinders[slot]?.let {
                return it
            }
            val serviceName = "$MODEM_SERVICE_NAME_PREFIX${slot + 1}"
            return try {
                HwBinder.getService(MODEM_DESCRIPTOR, serviceName).also {
                    if (!it.linkToDeath({ onModemDied(slot) }, 0)) {
                        throw RemoteException("$serviceName died")
                    }
                    setResponseFunctionsMtk(it, ResponseStub(slot))
                    modemBinders[slot] = it
                }
            } catch (e: RemoteException) {
                Log.e(TAG, "Failed to initialize $MODEM_DESCRIPTOR/$serviceName", e)
                null
            } catch (e: NoSuchElementException) {
                Log.w(TAG, "Service $MODEM_DESCRIPTOR/$serviceName not available")
                null
            }
        }
    }

    private fun onModemDied(slot: Int) {
        Log.w(TAG, "slot $slot IMtkRadioEx died")
        synchronized(lock) { modemBinders[slot] = null }
        failAllPending()
    }

    private fun setResponseFunctionsMtk(binder: IHwBinder, response: HwBinder) {
        val data = HwParcel()
        val reply = HwParcel()
        try {
            data.writeInterfaceToken(MODEM_DESCRIPTOR)
            data.writeStrongBinder(response)
            data.writeStrongBinder(null)
            binder.transact(TRANSACTION_SET_RESPONSE_FUNCTIONS_MTK, data, reply, 0)
            reply.verifySuccess()
        } finally {
            data.releaseTemporaryStorage()
            reply.release()
        }
    }

    private fun sendResponseAcknowledgement(slot: Int) {
        val binder = synchronized(lock) { modemBinders[slot] } ?: return
        val data = HwParcel()
        val reply = HwParcel()
        try {
            data.writeInterfaceToken(MODEM_DESCRIPTOR)
            binder.transact(
                TRANSACTION_RESPONSE_ACKNOWLEDGEMENT_MTK,
                data,
                reply,
                IBinder.FLAG_ONEWAY,
            )
        } catch (e: RemoteException) {
            Log.w(TAG, "slot $slot responseAcknowledgementMtk failed", e)
        } finally {
            data.releaseTemporaryStorage()
            reply.release()
        }
    }

    private fun executeAtCommand(slot: Int, cmd: String, prefix: String): List<String>? {
        val binder = getModemBinder(slot) ?: return null
        val serial = nextSerial.incrementAndGet()
        val future = CompletableFuture<Response>()
        pendingRequests[serial] = future

        val data = HwParcel()
        val reply = HwParcel()
        try {
            data.writeInterfaceToken(MODEM_DESCRIPTOR)
            data.writeInt32(serial)
            data.writeStringVector(arrayListOf(cmd, prefix))
            binder.transact(TRANSACTION_SEND_REQUEST_STRINGS, data, reply, IBinder.FLAG_ONEWAY)
            Log.i(TAG, "slot $slot AT> $cmd")
        } catch (e: RemoteException) {
            pendingRequests.remove(serial)
            Log.e(TAG, "slot $slot sendRequestStrings failed", e)
            return null
        } finally {
            data.releaseTemporaryStorage()
            reply.release()
        }

        val response =
            try {
                future.get(AT_CMD_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (e: Exception) {
                pendingRequests.remove(serial)
                Log.e(TAG, "slot $slot AT command '$cmd' timed out or failed", e)
                return null
            }
        if (response.error != 0) {
            Log.e(TAG, "slot $slot AT command '$cmd' returned RIL error ${response.error}")
            return null
        }
        return response.data
    }

    private fun failAllPending() {
        for (key in pendingRequests.keys.toList()) {
            pendingRequests.remove(key)?.complete(Response(-1, emptyList()))
        }
    }

    companion object {
        private const val MODEM_DESCRIPTOR = "vendor.mediatek.hardware.mtkradioex@3.0::IMtkRadioEx"
        private const val RESPONSE_DESCRIPTOR =
            "vendor.mediatek.hardware.mtkradioex@3.0::IMtkRadioExResponse"
        private const val MODEM_SERVICE_NAME_PREFIX = "mtkSlot"

        private const val TRANSACTION_RESPONSE_ACKNOWLEDGEMENT_MTK = 1
        private const val TRANSACTION_SET_RESPONSE_FUNCTIONS_MTK = 2
        private const val TRANSACTION_SEND_REQUEST_STRINGS = 101
        private const val TRANSACTION_SEND_REQUEST_STRINGS_RESPONSE = 62

        private const val RADIO_RESPONSE_INFO_SIZE = 12L
        private const val RESPONSE_SOLICITED_ACK_EXP = 2
        private const val AT_CMD_TIMEOUT_MS = 3000L
    }
}
