/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.nrmode

import android.content.Context
import android.provider.Settings

object NrConfig {
    const val TAG = "NrMode"

    // Switches in Settings.Global, both on by default

    fun imsControlEnabled(context: Context) = isEnabled(context, "nrmode_ims_control")

    fun pingpongEnabled(context: Context) = isEnabled(context, "nrmode_pingpong")

    private fun isEnabled(context: Context, key: String) =
        Settings.Global.getInt(context.contentResolver, key, 1) != 0
}
