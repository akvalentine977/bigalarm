package com.akvalentine.bigalarm.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/**
 * The overall sync state both apps show ([LinkStates]) and its words ([LinkTexts]): off unless
 * switched on; a Play services problem before anything else; a newcomer to confirm; the other app
 * missing or incompatible; connected only while a nearby peer is there; not in range with what
 * waits and when it was last heard from; looking otherwise. Per alarm, only what [SyncStatus] says:
 * "on both" never comes from anything but the peer's receipt.
 */
class SyncLinkStateTest {

    private val zone = ZoneId.of("America/New_York")
    private val now = ZonedDateTime.of(2026, 12, 26, 15, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val on = LinkFacts(
        enabled = true, services = ServicesState.OK, peer = PeerPhase.NONE, candidate = null, target = false,
        nodeWithoutApp = false, incompatible = false, waiting = 0, lastContact = null,
    )

    @Test
    fun offUnlessSwitchedOnWhateverElseIsTrue() {
        assertEquals(LinkState.Off, LinkStates.of(on.copy(enabled = false, target = true, peer = PeerPhase.PAIRED)))
    }

    @Test
    fun aPlayServicesProblemComesFirst() {
        for (s in listOf(ServicesState.MISSING, ServicesState.TOO_OLD, ServicesState.NO_WEAR_LINK)) {
            assertEquals(LinkState.ServicesProblem(s), LinkStates.of(on.copy(services = s, target = true, peer = PeerPhase.STOPPED, candidate = "c")))
        }
    }

    @Test
    fun aNewcomerNeedsConfirmingBeforeAnythingIsSaidOfTheLink() {
        assertEquals(LinkState.NeedsConfirm("c"), LinkStates.of(on.copy(peer = PeerPhase.STOPPED, candidate = "c", target = true)))
    }

    @Test
    fun theOtherAppMissingOrIncompatible() {
        assertEquals(LinkState.OtherAppMissing, LinkStates.of(on.copy(incompatible = true, target = true)))
        assertEquals(LinkState.OtherAppMissing, LinkStates.of(on.copy(nodeWithoutApp = true, peer = PeerPhase.PAIRED)))
        assertEquals("a capable peer nearby wins over another node without the app", LinkState.Connected, LinkStates.of(on.copy(nodeWithoutApp = true, target = true)))
    }

    @Test
    fun connectedNotInRangeAndLooking() {
        assertEquals(LinkState.Connected, LinkStates.of(on.copy(target = true)))
        assertEquals(LinkState.NotInRange(3, 42L), LinkStates.of(on.copy(peer = PeerPhase.PAIRED, waiting = 3, lastContact = 42L)))
        assertEquals(LinkState.NotInRange(0, null), LinkStates.of(on.copy(peer = PeerPhase.BOOTSTRAPPING)))
        assertEquals(LinkState.Looking, LinkStates.of(on))
    }

    @Test
    fun titlesNameTheOtherDeviceAndTheirFacts() {
        fun t(s: LinkState) = LinkTexts.title(s, "phone", zone, true, now)
        assertEquals("Off", t(LinkState.Off))
        assertEquals("Looking for the phone", t(LinkState.Looking))
        assertEquals("Connected to the phone directly", t(LinkState.Connected))
        val earlier = now - 2 * 60 * 60_000L
        assertEquals("Phone not in range. 3 changes waiting. Last contact 13:00", t(LinkState.NotInRange(3, earlier)))
        assertEquals("Phone not in range. 1 change waiting. Last contact 13:00", t(LinkState.NotInRange(1, earlier)))
        assertEquals("Phone not in range. Nothing waiting. Last contact never", t(LinkState.NotInRange(0, null)))
        val yesterday = now - 26 * 60 * 60_000L
        assertEquals("Phone not in range. Nothing waiting. Last contact 25 Dec 13:00", t(LinkState.NotInRange(0, yesterday)))
        assertEquals("A new phone needs confirming", t(LinkState.NeedsConfirm("c")))
        assertEquals("Google Play services missing", t(LinkState.ServicesProblem(ServicesState.MISSING)))
        assertEquals("Google Play services too old", t(LinkState.ServicesProblem(ServicesState.TOO_OLD)))
        assertEquals("No Wear OS link on this device", t(LinkState.ServicesProblem(ServicesState.NO_WEAR_LINK)))
        assertEquals("Big Alarm on the phone is missing, of another version, or its sync is off", t(LinkState.OtherAppMissing))
    }

    @Test
    fun alarmWordsComeOnlyFromTheSyncStatus() {
        fun long(s: AlarmSyncStatus) = LinkTexts.alarm(s, "watch", "phone", short = false, zone = zone, is24h = true, now = now)
        fun short(s: AlarmSyncStatus) = LinkTexts.alarm(s, "watch", "phone", short = true, zone = zone, is24h = true, now = now)
        assertEquals("Only on this watch", long(AlarmSyncStatus.OnlyHere))
        assertEquals("Waiting for the phone", long(AlarmSyncStatus.Waiting))
        assertEquals("On both (as of 15:00)", long(AlarmSyncStatus.OnBoth(null, off = false, asOf = now)))
        assertEquals("The phone could not schedule it: no permission", long(AlarmSyncStatus.PeerCannotSchedule("no permission", now)))
        assertEquals("Paused: a new phone needs confirming", long(AlarmSyncStatus.Stopped))
        val words = listOf(
            AlarmSyncStatus.OnlyHere, AlarmSyncStatus.Waiting, AlarmSyncStatus.OnBoth(1L, false, now),
            AlarmSyncStatus.PeerCannotSchedule("x", now), AlarmSyncStatus.Stopped,
        ).map(::short)
        assertEquals(listOf("local", "waiting", "on both", "problem", "paused"), words)
        assertTrue("short words are short", words.all { it.length <= 7 })
    }

    @Test
    fun idsAreShortened() {
        assertEquals("12345678", LinkTexts.shortId("12345678-aaaa-4bbb-8ccc-dddddddddddd"))
        assertEquals("ab", LinkTexts.shortId("ab"))
        assertFalse(LinkTexts.shortId("12345678-aaaa").contains("aaaa"))
    }

    @Test
    fun englishMonthWhateverTheDefaultLocale() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.FRANCE)
            val yesterday = now - 26 * 60 * 60_000L
            assertTrue(LinkTexts.title(LinkState.NotInRange(0, yesterday), "watch", zone, true, now).endsWith("25 Dec 13:00"))
        } finally {
            Locale.setDefault(saved)
        }
    }
}
