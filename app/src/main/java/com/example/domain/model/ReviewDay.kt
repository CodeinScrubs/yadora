package com.example.domain.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Which day a review happened on, when it was not today (the owner's decision, 2026-10-09).
 *
 * By default a rating is saved as "finished just now". A "Reviewed: today" chip on the rating screen can say yesterday or
 * an earlier day, and the day of a logged review can be corrected from the topic's history. Only the DAY is chosen:
 * FSRS-6 counts whole local calendar days ([com.example.domain.srs.MedScheduler.modelElapsedDays]), so the hour only
 * keeps a topic's reviews in the order they happened. Pure, so the bounds and the times are tested on their own.
 */
object ReviewDay {
    /** How far back a correction of a topic's first log may go, when no earlier review bounds it. */
    const val FIRST_LOG_DAYS_BACK = 365L

    fun day(millis: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

    /**
     * The day a FIRST rating starts out with: null is "today", the moment of the rating, and a date only when the learner
     * SAID the topic was studied on an earlier day, by moving its study date before the day they added it.
     *
     * The owner's rule is that a topic counts as studied when it is rated, and the Add screen says so ("the review
     * schedule counts from that rating"). A study date nobody touched is only the day the topic was ADDED: taking it for
     * the day of study (2026-12-01 to 12-22) anchored a topic added on Monday and studied on Thursday to Monday, so it
     * could come straight back as due. The study day stays on the menu either way ([earliestForRating]).
     */
    fun defaultFirstStudyDate(studiedAt: Long, createdAt: Long, now: Long, zone: ZoneId): LocalDate? =
        day(studiedAt, zone).takeIf { it < day(createdAt, zone) && it < day(now, zone) }

    /**
     * The earliest day a NEW rating may claim: the day of the topic's last review, or for a topic never rated the day it
     * was studied. Never after today.
     */
    fun earliestForRating(lastReviewedAt: Long?, studiedAt: Long, now: Long, zone: ZoneId): LocalDate =
        minOf(day(now, zone), day(lastReviewedAt ?: studiedAt, zone))

    /**
     * The time a new rating claimed for [chosen] is saved with: [now] for today; otherwise that day at this hour, kept
     * after the topic's last review (two reviews of one day stay in their order) and never after [now].
     */
    fun timeForRating(chosen: LocalDate, now: Long, lastReviewedAt: Long?, zone: ZoneId): Long {
        if (chosen >= day(now, zone)) return now
        val atThisHour = chosen.atTime(Instant.ofEpochMilli(now).atZone(zone).toLocalTime()).atZone(zone).toInstant().toEpochMilli()
        val afterLast = if (lastReviewedAt != null && atThisHour <= lastReviewedAt) lastReviewedAt + 1 else atThisHour
        return minOf(afterLast, now)
    }

    /**
     * The days a logged review may be moved to: from the day of the review saved before it to the day of the one saved
     * after it (or today), so a correction never changes the order of a topic's reviews. Null when no time fits (a
     * clock that went back can leave the neighbours in the wrong order, or the review before it after now).
     *
     * Judged on the times [timeForCorrection] can give, not only on the days: with the clock set back since the review
     * before, its day could be today while every time after it lay after now, so the picker offered today and the
     * repository then refused the move, without a word (a production review, 2026-10-10).
     */
    fun correctionRange(previous: Long?, next: Long?, now: Long, zone: ZoneId): ClosedRange<LocalDate>? {
        if (previous == Long.MAX_VALUE || next == Long.MIN_VALUE) return null
        val earliest = previous?.let { it + 1 }
        val latest = minOf(now, next?.let { it - 1 } ?: now)
        if (earliest != null && earliest > latest) return null
        val first = earliest?.let { day(it, zone) } ?: day(now, zone).minusDays(FIRST_LOG_DAYS_BACK)
        val last = day(latest, zone)
        return if (first <= last) first..last else null
    }

    /**
     * The time a corrected review is saved with: [chosen] at the review's own hour, kept strictly between its
     * neighbours and never after [now]. For a day in [correctionRange] that time exists, and it lies on [chosen].
     */
    fun timeForCorrection(chosen: LocalDate, original: Long, previous: Long?, next: Long?, now: Long, zone: ZoneId): Long {
        var t = chosen.atTime(Instant.ofEpochMilli(original).atZone(zone).toLocalTime()).atZone(zone).toInstant().toEpochMilli()
        if (next != null && t >= next) t = next - 1
        t = minOf(t, now)
        if (previous != null && t <= previous) t = previous + 1
        return t
    }
}
