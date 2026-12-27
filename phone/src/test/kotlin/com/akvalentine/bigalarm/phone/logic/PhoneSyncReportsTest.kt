package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.alarm.ScheduleReporter
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.DefinitionRecord
import com.akvalentine.bigalarm.core.OccurrenceKey
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.Revision
import com.akvalentine.bigalarm.core.ScheduleReport
import com.akvalentine.bigalarm.core.SyncedAlarm
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the phone tells the watch about its own scheduling of an alarm (plan milestone 4, item 3:
 * "needs permission" is a state of its own): a registration the system refused is reported as
 * refused, with its reason, never as scheduled; otherwise what the shared scheduler recorded.
 */
class PhoneSyncReportsTest {

    private val uuid = "123e4567-e89b-42d3-a456-426614174000"
    private val key = AttemptKey(OccurrenceKey(uuid, 2, 1_800_000_000_000), 0)
    private fun record(enabled: Boolean = true) = DefinitionRecord(
        uuid, Revision(5, ""),
        SyncedAlarm("n", 7, 0, enabled, Repeat(RepeatType.DAILY), true, false, null, false, 1, 2, null),
    )
    private val recorded = ScheduleReporter { ScheduleReport(ScheduleReport.State.SCHEDULED, 1_800_000_000_000) }

    @Test
    fun aRefusedRegistrationIsReportedAsRefusedNeverAsScheduled() = runTest {
        val ledger = ExactLedger()
        ledger.refused(key, 1_800_000_000_000)
        val report = PhoneScheduleReports(ledger, recorded).report(record())
        assertEquals(ScheduleReport.State.DENIED, report.state)
        assertEquals("exact alarms not allowed on the phone", report.reason)
    }

    @Test
    fun otherwiseWhatTheSchedulerRecorded() = runTest {
        val ledger = ExactLedger()
        ledger.scheduled(key, 1_800_000_000_000)
        assertEquals(ScheduleReport(ScheduleReport.State.SCHEDULED, 1_800_000_000_000), PhoneScheduleReports(ledger, recorded).report(record()))
        val off = ExactLedger().also { it.refused(key, 1) }
        assertEquals("an alarm switched off is not reported refused", ScheduleReport.State.SCHEDULED, PhoneScheduleReports(off, recorded).report(record(enabled = false)).state)
    }
}
