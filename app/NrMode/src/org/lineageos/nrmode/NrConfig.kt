/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.nrmode

import android.content.Context
import android.os.SystemProperties
import android.provider.Settings

object NrConfig {
    const val TAG = "NrMode"

    // Oplus NR modes
    const val MODE_NSA_PRE = 0
    const val MODE_NSA_ONLY = 1
    const val MODE_SA_ONLY = 2
    const val MODE_SA_PRE = 3

    // Carrier config keys
    const val KEY_AUTO_MODE = "carrier_oplus_auto_nr_mode"
    const val KEY_AUTO_MODE_SUB = "carrier_oplus_auto_nr_mode_sub"
    const val KEY_SA_CALL_FAIL_THRESHOLD = "carrier_sa_call_fail_threshold"
    const val KEY_SA_CALL_FAIL_TIMER = "carrier_diasble_sa_timer"
    const val KEY_SA_CALL_BACKOFF = "carrier_sa_backoff"

    const val TEST_PLMN = "00101"

    // RIL radio technology
    const val RIL_RAT_NR = 20

    fun isValidMode(mode: Int) = mode in MODE_NSA_PRE..MODE_SA_PRE

    fun hasSa(mode: Int) = mode != MODE_NSA_ONLY && isValidMode(mode)

    fun stripSa(mode: Int) =
        if (mode == MODE_NSA_PRE || mode == MODE_SA_PRE) MODE_NSA_ONLY else mode

    private fun toMtkMode(mode: Int) =
        when (mode) {
            MODE_NSA_PRE,
            MODE_SA_PRE -> 7
            MODE_NSA_ONLY -> 5
            MODE_SA_ONLY -> 3
            else -> -1
        }

    fun ratOrder(mode: Int) =
        if (mode == MODE_SA_ONLY || mode == MODE_SA_PRE) "4,128,4,2,1" else "4,4,2,1,128"

    fun e5gopt(mode: Int): String {
        val mtkMode = toMtkMode(mode)
        if (mtkMode != 7) {
            return mtkMode.toString()
        }
        return "$mtkMode,${SystemProperties.getInt(PROP_E5GOPT_OPTION, 1)}"
    }

    /**
     * Mode from the modem's E5GOPT? and EPRATL? replies, or -1 if unknown. As stock
     * converMtkModeToAp, with the search order read back instead of the saved acq_rat_prefer.
     */
    fun modeOf(e5gopt: String?, ratOrder: String?) =
        when (e5gopt?.substringBefore(',')?.trim()?.toIntOrNull()) {
            7 -> if (ratOrder == ratOrder(MODE_SA_PRE)) MODE_SA_PRE else MODE_NSA_PRE
            5 -> MODE_NSA_ONLY
            3 -> MODE_SA_ONLY
            else -> -1
        }

    fun defaultAutoMode(dds: Boolean): Int {
        val mode =
            SystemProperties.getInt(if (dds) PROP_AUTO_MODE else PROP_AUTO_MODE_SUB, MODE_NSA_ONLY)
        return if (isValidMode(mode)) mode else MODE_NSA_ONLY
    }

    fun saRecoverTime(context: Context) =
        getLong(
            context,
            "nrmode_sa_recover_time_ms",
            SystemProperties.getLong("ro.oplus.radio.sa_backoff_recover_time", 3600000L),
        )

    fun tacTimer(context: Context) =
        getLong(
            context,
            "nrmode_tac_timer_ms",
            SystemProperties.getInt("ro.oplus.radio.tac_changed_timer", 10) * 60000L,
        )

    fun apmDelay(context: Context) = getLong(context, "nrmode_apm_delay_ms", 1000L)

    fun imsControlEnabled(context: Context) = getLong(context, "nrmode_ims_control", 0L) != 0L

    fun imsTime(context: Context) = getLong(context, "nrmode_ims_time_ms", 60000L)

    fun callFailRecoverTime(context: Context) =
        getLong(context, "nrmode_call_fail_recover_ms", 7200000L)

    fun pingpongEnabled(context: Context) = getLong(context, "nrmode_pingpong", 1L) != 0L

    private fun getLong(context: Context, key: String, def: Long) =
        Settings.Global.getLong(context.contentResolver, key, def)

    private const val PROP_E5GOPT_OPTION = "persist.sys.oplus.radio.mtk_sa_e5gopt_option"
    private const val PROP_AUTO_MODE = "ro.oplus.radio.auto_nr_mode"
    private const val PROP_AUTO_MODE_SUB = "ro.oplus.radio.auto_nr_mode_sub"
}
