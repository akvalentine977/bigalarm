package com.akvalentine.bigalarm.ui

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmBackup
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * What an import is offered from ([ImportOffers]): the export file's text, or the JSON handed to
 * the launcher activity in an extra. The extras come from any app on the watch, so a payload that
 * is too large, not base64 or not a backup is refused with a plain message and never decoded
 * further; nothing here writes anything.
 */
class ImportOffersTest {

    private val alarms = listOf(
        Alarm(name = "Walk", hour = 7, minute = 30, repeat = Repeat(RepeatType.DAILY), createdAt = 1),
        Alarm(name = "Pills \"am\"", hour = 8, minute = 0, createdAt = 2),
    )
    private val json = AlarmBackup.encode(alarms, exportedAt = 3)
    private val base64 = Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))

    private fun assertRefused(what: String, offer: ImportOffer?, vararg words: String) {
        assertTrue("$what: refused, was $offer", offer is ImportOffer.Refused)
        val message = (offer as ImportOffer.Refused).message
        for (word in words) assertTrue("$what: \"$message\" should mention \"$word\"", message.contains(word))
        assertTrue("$what: \"$message\" says nothing was changed", message.contains("Nothing was changed"))
    }

    @Test
    fun theFilesTextIsOfferedAsItsAlarms() {
        assertEquals(ImportOffer.Ready(alarms), ImportOffers.fromFileText(json))
    }

    @Test
    fun noFileAndARefusedFileGivePlainMessages() {
        assertRefused("no file", ImportOffers.fromFileText(null), "No backup", "bigalarm-alarms.json")
        assertRefused("not JSON", ImportOffers.fromFileText("garbage"), "not a Big Alarm backup")
        assertRefused("another format", ImportOffers.fromFileText(json.replace("bigalarm-alarms", "other")), "not a Big Alarm backup")
        assertRefused("newer", ImportOffers.fromFileText(json.replace("\"version\": 1", "\"version\": 2")), "newer")
        assertRefused("damaged", ImportOffers.fromFileText(json.replace("\"hour\": 7", "\"hour\": 31")), "damaged", "hour")
    }

    @Test
    fun noExtraMeansNoOffer() {
        assertNull(ImportOffers.fromExtras(null, null))
    }

    @Test
    fun jsonAndBase64ExtrasAreOfferedAlike() {
        assertEquals("JSON", ImportOffer.Ready(alarms), ImportOffers.fromExtras(json, null))
        assertEquals("base64", ImportOffer.Ready(alarms), ImportOffers.fromExtras(null, base64))
        val wrapped = base64.chunked(76).joinToString("\n") + "\n"
        assertEquals("base64 wrapped at 76 columns, as base64(1) writes it", ImportOffer.Ready(alarms), ImportOffers.fromExtras(null, wrapped))
    }

    @Test
    fun anOversizedExtraIsRefusedWhicheverItIs() {
        val big = " ".repeat(ImportOffers.MAX_EXTRA_CHARS - json.length) + json
        assertEquals("exactly at the limit", ImportOffer.Ready(alarms), ImportOffers.fromExtras(big, null))
        assertRefused("one over, JSON", ImportOffers.fromExtras(" $big", null), "too large")
        assertRefused("one over, base64", ImportOffers.fromExtras(null, "A".repeat(ImportOffers.MAX_EXTRA_CHARS + 1)), "too large")
    }

    @Test
    fun malformedExtrasAreRefused() {
        assertRefused("not base64", ImportOffers.fromExtras(null, "%%% not base64 %%%"), "base64")
        assertRefused("base64 of garbage", ImportOffers.fromExtras(null, Base64.getEncoder().encodeToString("nope".toByteArray())), "not a Big Alarm backup")
        assertRefused("JSON of garbage", ImportOffers.fromExtras("{", null), "not a Big Alarm backup")
        assertRefused("empty JSON", ImportOffers.fromExtras("", null), "not a Big Alarm backup")
    }
}
