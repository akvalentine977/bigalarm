package com.akvalentine.bigalarm.phone.logic

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * Calendar days as the phone stores them: civil dates ([LocalDate.toEpochDay]), as the watch and
 * the shared schedule rules do. Pure Kotlin.
 *
 * The Material 3 date picker works in UTC: it shows the day of a selection's epoch millis in UTC
 * and hands back the chosen day as its midnight in UTC. Converting that with the phone's own zone
 * would give the day before west of UTC (in Denver, midnight UTC is 17:00 the previous day), so
 * both directions here use UTC and nothing else.
 */
object CivilDates {

    /** The day the date picker's [millis] (midnight UTC of the chosen day) names. */
    fun fromPickerMillis(millis: Long): Long =
        Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate().toEpochDay()

    /** What to hand the date picker so it shows [epochDay] selected: that day's midnight in UTC. */
    fun toPickerMillis(epochDay: Long): Long =
        LocalDate.ofEpochDay(epochDay).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    /** Today, in [now]'s own zone (the phone's): the day the user sees on the clock. */
    fun today(now: ZonedDateTime): Long = now.toLocalDate().toEpochDay()
}
