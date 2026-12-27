/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.nrmode

import android.util.Log
import android.util.Xml
import java.io.File
import org.lineageos.nrmode.NrConfig.TAG
import org.xmlpull.v1.XmlPullParser

/** The lte_nr_pingpong issue of the stock weak-network-config.xml. */
class PingpongPolicy private constructor() {
    class Policy {
        var id = 0
        var enabled = true
        var platform = "all"
        var scenario = "all"
        var excluded = listOf<String>()
        var sub = "all"
        var wifi = "all"
        var count = 0
        var duration = 0
        var saBackoff = false
        var executeInterval = 20
        var keylogOnly = false
        var lteRsrp = Int.MIN_VALUE
        var lteSnr = Int.MIN_VALUE

        override fun toString() = "policy $id $scenario $count/${duration}s"
    }

    var maxCount = 2
        private set

    var interval = 1800
        private set

    val policies = mutableListOf<Policy>()

    private fun parse(parser: XmlPullParser) {
        var inIssue = false
        var cur: Policy? = null
        while (true) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> return
                XmlPullParser.END_TAG ->
                    when (parser.name) {
                        "Issue" -> inIssue = false
                        "Policy" -> {
                            cur?.let { policies.add(it) }
                            cur = null
                        }
                    }
                XmlPullParser.START_TAG -> {
                    if (parser.name == "Issue") {
                        inIssue = parser.attr("name") == ISSUE
                    } else if (inIssue) {
                        cur = parseTag(parser, cur)
                    }
                }
            }
        }
    }

    private fun parseTag(parser: XmlPullParser, cur: Policy?): Policy? {
        when (parser.name) {
            "CommonConfig" -> {
                maxCount = parser.intAttr("policy_execute_max_count", maxCount)
                interval = parser.intAttr("policy_execute_interval", interval)
            }
            "Policy" -> return Policy().apply { id = parser.intAttr("id", 0) }
            "DetectScene" ->
                cur?.apply {
                    enabled = parser.attr("enable") != "false"
                    platform = parser.attrOr("platform", "all")
                    scenario = parser.attrOr("user_scenario", "all")
                    excluded = parser.attrOr("exclude_user_scenario", "none").split(",")
                    sub = parser.attrOr("sub", "all")
                    wifi = parser.attrOr("wifi", "all")
                }
            "DetectThresh" ->
                cur?.apply {
                    count = parser.intAttr("count", 0)
                    duration = parser.intAttr("duration", 0)
                }
            "Action" ->
                cur?.apply {
                    saBackoff = parser.attrOr("api", "").contains("sa_backoff")
                    executeInterval = parser.intAttr("execute_interval", 20)
                    keylogOnly = parser.attr("only_report_keylog") == "true"
                }
            "ActionPreThresh" ->
                cur?.apply {
                    lteRsrp = parser.intAttr("lte_rsrp", Int.MIN_VALUE)
                    lteSnr = parser.intAttr("lte_snr", Int.MIN_VALUE)
                }
        }
        return cur
    }

    companion object {
        private const val CONFIG = "/system_ext/etc/weak-network-config.xml"
        private const val ISSUE = "lte_nr_pingpong"

        fun load(): PingpongPolicy {
            val config = PingpongPolicy()
            runCatching {
                    File(CONFIG).inputStream().use {
                        val parser = Xml.newPullParser()
                        parser.setInput(it, null)
                        config.parse(parser)
                    }
                }
                .onFailure {
                    Log.w(TAG, "failed to read $CONFIG, using stock defaults", it)
                    config.policies.clear()
                }
            if (config.policies.isEmpty()) {
                config.policies.add(
                    Policy().apply {
                        id = 4
                        excluded = listOf("deepsleep", "wx_video_call", "game")
                        count = 6
                        duration = 50
                        saBackoff = true
                        lteRsrp = -100
                        lteSnr = 3
                    }
                )
            }
            Log.d(
                TAG,
                "pingpong: max ${config.maxCount}/day, interval ${config.interval}s, " +
                    config.policies,
            )
            return config
        }

        private fun XmlPullParser.attr(name: String): String? =
            getAttributeValue(null, name)?.trim()

        private fun XmlPullParser.attrOr(name: String, def: String) =
            attr(name)?.takeIf { it.isNotEmpty() } ?: def

        private fun XmlPullParser.intAttr(name: String, def: Int) =
            attr(name)?.split(",")?.first()?.trim()?.toIntOrNull() ?: def
    }
}
