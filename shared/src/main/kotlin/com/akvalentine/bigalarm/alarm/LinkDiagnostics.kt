package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.LinkTexts
import com.akvalentine.bigalarm.core.ServicesState
import java.time.ZoneId

/**
 * The lines of the sync's diagnostics screen, the same on both apps: what the owner reads out when
 * the link is checked on the real pair (does a node stay nearby with Bluetooth off?). Ids are
 * shortened ([LinkTexts.shortId]); a node's display name is shown (it is the device's own name, on
 * the owner's screen only, never in a log); no alarm name is ever in a [LinkReport].
 */
object LinkDiagnostics {
    data class Line(val label: String, val value: String)

    fun lines(report: LinkReport, origin: String, here: String, zone: ZoneId, is24h: Boolean, now: Long): List<Line> {
        fun at(t: Long?) = t?.let { LinkTexts.moment(it, zone, is24h, now) } ?: "never"
        val services = when (report.services.state) {
            ServicesState.OK -> "OK"
            ServicesState.MISSING -> "missing"
            ServicesState.TOO_OLD -> "too old"
            ServicesState.NO_WEAR_LINK -> "no Wear OS link"
        }
        val lines = mutableListOf(
            Line("Sync", if (report.enabled) "on" else "off"),
            Line("Play services", "${report.services.version ?: "not installed"}, $services"),
            Line("This $here", LinkTexts.shortId(origin)),
        )
        if (report.nodes.isEmpty()) lines += Line("Connected nodes", "none")
        for (node in report.nodes) {
            lines += Line(
                "Node ${LinkTexts.shortId(node.id)}",
                "${node.displayName}; nearby: ${if (node.nearby) "yes" else "no"}; Big Alarm sync: ${if (node.capable) "yes" else "no"}",
            )
        }
        lines += Line("Sending to", report.target?.let(LinkTexts::shortId) ?: "nobody")
        lines += Line("Last sent", report.lastSentAt?.let { "${at(it)}, ${report.lastSentBytes} bytes" } ?: "never")
        lines += Line("Last received", report.lastReceivedAt?.let { "${at(it)}, ${report.lastReceivedBytes} bytes" } ?: "never")
        lines += Line("Last contact", at(report.lastContact))
        lines += Line("Changes waiting", report.waiting.toString())
        lines += Line("Last error", report.lastError?.let { "${at(report.lastErrorAt)}: $it" } ?: "none")
        return lines
    }
}
