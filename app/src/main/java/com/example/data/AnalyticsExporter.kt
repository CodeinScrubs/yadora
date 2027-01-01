package com.example.data

import android.content.Context
import androidx.room.withTransaction
import com.example.MedReviewApplication
import com.example.data.JsonStreams.jsonValue
import com.example.data.local.entity.REVIEW_HISTORY_ORDER
import org.json.JSONArray
import org.json.JSONObject

/**
 * Exports a diagnostic/analytics snapshot of study units + review logs as JSON. NOT fully anonymous:
 * it includes subject/collection names, device manufacturer/model, and the crash-log tail (the
 * Settings copy discloses exactly this). Topic titles and notes are never included.
 *
 * Each unit's review history (the ordered sequence of `reviewedAt` + `memoryRating`) plus its current
 * FSRS state (stability/difficulty/reviewCount/lapseCount) is exactly what's needed to later analyze
 * how well the scheduler is performing and to optimize FSRS parameters / desired retention across
 * several users. Titles and notes are intentionally omitted; still treat it as a SENSITIVE
 * diagnostic file (it names subjects/collections, device model, crash tail), not an anonymous one.
 */
object AnalyticsExporter {

    /**
     * What the fields mean, inside the file. An export gets handed to a person or an AI months later,
     * without the source; the traps below (which rows are recalls, which clock a date is on, which model a
     * prediction came from) are exactly the ones that make an analysis silently wrong.
     */
    private fun fieldGuide(): JSONObject = JSONObject().apply {
        put("purpose", "One learner's Yadora history for analysing and tuning the scheduler. Yadora schedules WHEN to review a " +
            "topic; the review itself is done by any method, mostly outside the app. No topic titles, notes, prompts or key points.")
        put("times", "Epoch milliseconds (UTC). Local dates need environment.timeZoneId. Day counts on FSRS-6 logs are whole LOCAL calendar days.")
        put("recallOutcome", "reviewLogs with logType RECALL: memoryRating is the learner's own judgement, given after the review. " +
            "Since 2026-10-09 (ratingDef=2 in its REVIEW_FORECAST): Forgot = most of the topic was gone when the learner came " +
            "back to it, even if they know it well now after reading; Hard/Good/Easy = their overall judgement (what was still " +
            "there, current mastery, how heavy the topic is). Before (no ratingDef): 'what you still knew before rereading or " +
            "checking answers'. Forgot = 0 and Hard/Good/Easy = 1 are a self-rating, not a recall test, an item score or an exam outcome.")
        put("firstStudy", "logType FIRST_STUDY: the rating given right after first studying the topic. memoryRating Easy/Good/Hard " +
            "there means topic difficulty Easy/Medium/Hard (initialDifficulty), NOT a recall. The schedule counts from this moment. " +
            "A later FIRST_STUDY row on the same topic (only after a merge) is a re-exposure, never a recall.")
        put("retrievabilityAtReview", "The memory model's predicted recall probability at the moment of the review, on the log's own " +
            "model (schedulerVersion) and weight set (parameterSetId; 0 = published FSRS-6 defaults), BEFORE the per-user " +
            "calibration. Pool predictions only within one (schedulerVersion, parameterSetId). A rating correction replays " +
            "the topic's history on the set it is on now and rewrites this value on its other rows: a row reviewed before " +
            "its set's activatedAt (memoryParameterSets), or a later row of a topic whose rating was corrected (a RATING_CORRECTED " +
            "event made after it), was recomputed, not predicted, and the app's calibration leaves it out. A REVIEW_DATE_CORRECTED " +
            "event recomputes the moved review's own row as well.")
        put("calibrationScaleAtReview", "The per-user multiplier applied to the memory interval when this review was scheduled " +
            "(1 = none). Calibrated recall = (1 + ((p^(1/decay)) - 1) / scale)^decay with decay = -w20 of the log's weight set.")
        put("intervals", "nextIntervalDays is the MEMORY interval actually scheduled (after calibration, caps and +-5% fuzz). The topic " +
            "can return sooner through the understanding repair clock (understandingRating Partial/Confused) or later through a user " +
            "deferral (deferralsBeforeThisReview).")
        put("adherence", "scheduledForAt / daysLate are reconstructed from the previous review's MEMORY date; exact only when " +
            "deferralsBeforeThisReview = 0. A negative daysLate is either an early review (sessionKind TOPIC or AHEAD) or the " +
            "understanding repair clock bringing the topic back before its memory date (previous understandingRating Partial or " +
            "Confused); tools/pilot/analyze.py reconstructs the date that actually applied.")
        put("reviewMethods", "Optional, several allowed: Questions (question bank, past papers, flashcards), Reading, Lecture, Other. " +
            "Empty = not said. questionsCorrect/questionsTotal: optional score for that review, -1 = not recorded.")
        put("sessionKind", "PLAN = today's share within the daily limit, EXTRA = due below its line ('review more anyway' before " +
            "2026-10-09), TOPIC = one topic opened elsewhere (the Library, 'Save and rate now'), AHEAD = 'next up, weakest first' " +
            "(not yet due; the 'review ahead' session before 2026-10-09). Since 2026-10-09 Today has no sessions: each topic is " +
            "picked and opened on its own, and keeps where it was in Today's list. Null = logged before v12.")
        put("understandingRating", "'How well do you understand it now?' Confused / Partial / Clear. NotAsked: after Forgot, " +
            "which skipped the question until 2026-10-09; it is asked after Forgot too since then (the date stays tomorrow).")
        put("studyMinutes", "The learner's rough estimate of how long this review or first study took, from quick choices " +
            "(10, 20, 30, 45, 60 = 60 or more); -1 = not given, which is NOT zero. Optional and often skipped, so report how " +
            "many reviews carry one before using it. Not reviewDurationMs (the seconds the rating screen was open).")
        put("studyMinutesCensored", "True for the 60+ choice. Its value is a lower bound. False also for missing (-1).")
        put("loggedAt", "When the review was saved, on the phone's clock. reviewedAt is when it happened: the learner can say it " +
            "was an earlier day ('Reviewed: yesterday', then reviewedAt is that day at this hour) or correct the day later " +
            "(REVIEW_DATE_CORRECTED). -1 = saved before export v16.")
        put("consistency", "consistency.issues lists broken invariants: each one is a bug report, not a statistic. Empty is expected.")
        put("lastCrashLog", "The end of the phone's crash log: builds, exception classes and stack frames. The messages are " +
            "left out since export v18, because one can quote what the learner typed; the whole log stays on the phone.")
        put("eventLogs", "Non-review actions, oldest first (id is the order they were saved in, since export v18): STUDY_ACTION, PROCRASTINATE (a topic's 'Not today'), PROCRASTINATE_ALL " +
            "(the notification's 'Not today'), REDISTRIBUTE ('Spread out'), SNOOZE, MERGE, NOTIF_SHOWN (a reminder posted; " +
            "source=alarm, snooze, safety_worker or boot_catchup, the last two being catch-ups for an alarm that did not come), " +
            "MISSED_REMINDER_REPORT (the learner's own report, with a snapshot), REMINDER_FIRED, REMINDERS_ON / REMINDERS_OFF " +
            "(the Settings switch), APP_OPENED (from=notification, alarm or widget: a tap that opened the app; since " +
            "2026-10-09 also topic, a topic's own notification, and topics, their group), TOPIC_NOTIFICATION_HIDDEN (unitId: " +
            "a topic's notification swiped away, so it stays away until the next chosen reminder time; not a review, not a " +
            "deferral), " +
            "RATING_CORRECTED (log=<id> memory=<before>><after> understanding=<before>><after>: the log itself holds the " +
            "corrected answer, and every later log of that topic was recomputed), DAILY_SNAPSHOT (dailySnapshot below), " +
            "APP_VERSION (code=<new> name=<name> previous=<old code> installed=<epoch ms>, 0 = a fresh install or the first " +
            "build that records it; written when a new build, or a reinstall of the same version code, first opens or its " +
            "6-hourly worker first runs, so a change in the logs can be dated to an update), TIME_ZONE (zone=<id> " +
            "offset=<+hh:mm> previous=<id or none>: the zone the phone counts its days in, recorded whenever it differs " +
            "from the last one seen; a review's elapsedDays are local calendar days in the zone it was saved in, the zone " +
            "its REVIEW_FORECAST names), " +
            "SETTINGS_CHANGED (key=daily_review_limit|desired_retention|reminder_time old=<v> new=<v>: when the learner " +
            "changed a setting the plan depends on) and the PERSONAL_MODEL family. RATING_CORRECTED also carries " +
            "upto=<id>: the topic's last log when the correction replayed it; the logs after log=<id> up to it were " +
            "recomputed (an event without upto: the later logs reviewed before it). REVIEW_DATE_CORRECTED (log=<id> upto=<id> " +
            "from=<ms> to=<ms> zone=<id>, since export v16, zone since app 1.1.3): the day a logged review happened was " +
            "moved, and its log and the logs after it up to upto were recomputed (its elapsedDays and the next log's " +
            "counted again, in that zone).")
        put("reviewDurationMs", "How long the review screen showed the topic before the rating, capped at 30 minutes. NOT " +
            "the time the review took: a review is done by any method, mostly outside the app (a question bank, a book).")
        put("reviewForecast", "REVIEW_FORECAST events (v=1) are immutable snapshots saved atomically with a review: log=<id> joins " +
            "to reviewLogs even after a merge. p is the raw prediction from pre-review stability/difficulty, elapsed is the " +
            "day count actually used in zone, model/set/policy identify the computation, memory/understanding are the " +
            "original subjective post-study answers. A correction or replay does not rewrite this event; Undo removes it. " +
            "memoryDue/repairDue/effectiveDue/deferredUntil are the stored dates before the review; dueContext classifies " +
            "availability by the end of that local day (not the user's motive). FIRST_STUDY is not delayed-recall evidence. " +
            "Older reviews have no forecast event: do not backfill one from a later replay. These self-ratings are a proxy, " +
            "not objectively measured recall or proof of an educational benefit. ratingDef (2 since 2026-10-09; absent = 1) says " +
            "which meaning the memory rating had (recallOutcome). tools/pilot/forecast_audit.py reads them.")
        put("dailySnapshot", "DAILY_SNAPSHOT: at most one per local day, written when the app first opens that day or by the " +
            "6-hourly safety worker, whichever comes first (its time says which part of the day; a day without one is a day " +
            "the phone ran neither). Counts only, no content. detail: active (topics not archived or deleted), rated (with a " +
            "first rating), due (effective date by the end of that day, first ratings included), overdue (due before that " +
            "day), oldest_overdue_days, first (first ratings waiting), offered (that day's plan under the daily limit), held " +
            "(reviews the limit held for a later day), done (reviews already done that day when it was written), deferred " +
            "(topics whose current date came from 'Not today' or 'Spread out'), limit (the daily limit), source (app: the app " +
            "opening; worker: the 6-hourly worker). One taken after some of the day's reviews counts fewer overdue topics: " +
            "compare snapshots with done=0 for a trend.")
        put("historyOrder", "Walk a topic's reviewLogs by id, the order they were saved, not by reviewedAt: a phone clock set " +
            "back between two reviews gives the later one the earlier time. The app replays in id order, and elapsedDays is " +
            "never negative.")
        put("reminderFired", "REMINDER_FIRED: one per reminder alarm that reached the app. detail: slot (primary = the set time " +
            "and its ~3-hourly repeats, secondary, snooze, test), scheduled (epoch ms it was armed for), late_s (seconds after " +
            "that), exact (1 = exact alarm), idle (Doze), saver (battery saver), bucket (standby: 10 active, 20 working set, " +
            "30 frequent, 40 rare, 45 restricted), outcome (posted, nothing_due, just_shown, not_posted, error, test; since " +
            "2026-10-09 also repeat: a ~3-hourly repeat of the chain, which posts nothing new and makes no sound) and due. " +
            "A day with reminders on and no fire at all is a reminder the phone never delivered.")
        put("reminderHealth", "Read at export: notifications allowed, the reminder channel on, exact alarms allowed, full-screen " +
            "alarm allowed, battery optimization ignored, background restricted, standby bucket, battery saver, the second " +
            "daily slot's hour, and when a reminder was last shown. Null = could not be read.")
        put("tools", "tools/pilot/analyze.py in the Yadora repository reads one or many of these files and writes a report.")
    }

    /** "yadora_research_YD-K7PM-3QXA_2026-09-24.json": who and when, readable in a chat or a folder. */
    fun fileName(context: Context, today: java.time.LocalDate = java.time.LocalDate.now()): String =
        "yadora_research_${ResearchId.get(context)}_$today.json"

    /**
     * Writes the export to cache/exports/ (the one directory the FileProvider exposes) and returns it.
     *
     * Every share gets a file of its own, and earlier ones stay for a day: the app it was shared with may read it only
     * when the learner presses Send. They were deleted at the next share, or replaced under the same name with other
     * contents (an outside audit, 2026-12-27).
     */
    suspend fun writeShareableFile(context: Context, now: Long = System.currentTimeMillis()): java.io.File {
        val dir = java.io.File(context.cacheDir, "exports").apply { mkdirs() }
        dir.listFiles()?.filter { it.lastModified() < now - SHARED_FILE_KEPT_MS }?.forEach { it.delete() }
        val time = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault())
        val file = java.io.File(
            dir,
            fileName(context, time.toLocalDate()).removeSuffix(".json") +
                time.format(java.time.format.DateTimeFormatter.ofPattern("_HHmmssSSS", java.util.Locale.ROOT)) + ".json",
        )
        try {
            file.outputStream().use { writeJson(context, it) }
        } catch (t: Throwable) {
            // A half-written file is never shared, but it should not sit in the cache either.
            file.delete()
            throw t
        }
        return file
    }

    private const val SHARED_FILE_KEPT_MS = 24L * 60 * 60 * 1000

    private val STACK_FRAME = Regex("""\s*(at [\w.$<>/-]+\([\w .:$~-]*\)|\.\.\. \d+ more)\s*""")
    private val CAUSE = Regex("""\s*(Caused by: |Suppressed: )[\w.$]+""")

    /**
     * A crash log with what locates the fault (the build, the exceptions' classes, the stack) and without the exceptions'
     * messages: a message can quote what the learner typed, and the research file is given to someone else. The whole log
     * stays on the phone.
     */
    internal fun withoutMessages(log: String): String {
        var exceptionNext = false
        return log.lineSequence().mapNotNull { line ->
            val heading = line.startsWith("=== ")
            val kept = when {
                heading || STACK_FRAME.matches(line) -> line
                // The line under a heading is the exception itself.
                exceptionNext -> line.substringBefore(':').trim().takeIf { name -> name.isNotEmpty() && name.none { it.isWhitespace() } }
                else -> CAUSE.find(line)?.takeIf { it.range.first == 0 }?.value
            }
            exceptionNext = heading
            kept
        }.joinToString("\n")
    }

    /** [writeJson] into a String, for tests and other small callers. */
    suspend fun buildJson(context: Context): String =
        java.io.ByteArrayOutputStream().also { writeJson(context, it) }.toString(Charsets.UTF_8.name())

    /**
     * The export, written straight to [out] as compact JSON. The small blocks are built as objects; the three
     * long arrays (topics, reviews, events) are streamed one record at a time ([JsonStreams]), so memory
     * stays the size of the entities however long the history. The caller owns and closes [out].
     */
    suspend fun writeJson(context: Context, out: java.io.OutputStream) {
        val app = context.applicationContext as MedReviewApplication
        val unitDao = app.database.studyUnitDao()
        val logDao = app.database.reviewLogDao()

        // Recently-deleted topics included: their logs are still in the DB, and an export where logs
        // reference a missing topic row would be internally inconsistent for analysis.
        // ONE transaction so every table reflects the same instant.
        lateinit var units: List<com.example.data.local.entity.StudyUnitEntity>
        lateinit var logs: List<com.example.data.local.entity.ReviewLogEntity>
        lateinit var events: List<com.example.data.local.entity.EventLogEntity>
        lateinit var subjects: List<com.example.data.local.entity.SubjectEntity>
        lateinit var systems: List<com.example.data.local.entity.SystemEntity>
        lateinit var parameterSets: List<com.example.data.local.entity.MemoryParameterSetEntity>
        app.database.withTransaction {
            parameterSets = app.database.memoryParameterSetDao().getAll()
            units = unitDao.getAllActiveOnce() + unitDao.getArchivedOnce() + unitDao.getRecentlyDeletedOnce()
            logs = logDao.getAllLogsOnce()
            events = app.database.eventLogDao().getAll()
            subjects = app.database.categoryDao().getAllSubjectsOnce()
            systems = app.database.categoryDao().getAllSystemsOnce()
        }
        val sp = context.getSharedPreferences("medreview_settings", Context.MODE_PRIVATE)

        val root = JSONObject()
        // v3: v5 honest-scheduling fields (modelDueAt/deferredUntil/deletedAt), per-log policy
        // snapshot, log ids (join key for STUDY_ACTION events), reminder/exam context.
        // v4: per-log adherence (scheduledForAt/daysLate) + the scheduler's own policy constants, so an
        // interval in the data can be checked against the policy that produced it without the source.
        // v5: per-topic memoryModel + understandingDueAt, and the model/parameter identity in the
        // policy block. Calibration MUST group by model — pooling FSRS-5 and FSRS-6 outcomes would
        // average two different curves and make the result meaningless.
        // v6: the device TIME ZONE (without it nothing in this file can be recomputed — see below),
        // a self-check block that makes the export say where it disagrees with itself, and honest
        // provenance on the reconstructed adherence fields.
        // v7: per-topic hasRecallPrompt — whether a topic defines what recall means. Only the flag:
        // the prompt text is the user's own content and stays out, exactly like titles and notes. It is
        // what lets calibration later be compared between topics that do and don't define "remembered".
        // v8: per-log calibrationScaleAtReview — the per-user interval correction each review was
        // scheduled with, so an interval in the data can still be recomputed from its inputs.
        // v9: key points. Per topic only their COUNT (the points themselves are the user's own content,
        // like titles and notes); per log how the review scored against them, which is what lets the
        // ratings of scored and unscored topics be compared.
        // v10: the personal memory model — every fit attempt with its held-out scores and weights, and the
        // weight set each topic and review belongs to. Calibration MUST group by (model, set).
        // v11: reviews are done by any method (questions, notes, a lecture, a video) and rated by how much
        // the learner still had when they came back to it. The key-point rating cap is retired, so every
        // new log records keyPointsTotal/keyPointsRecalled = -1 (older logs keep their scores), and the
        // daily limit counts the reviews already done today (dailyLimitIsPerDay).
        // v12: the pilot. A pseudonymous participant id (ResearchId) so several people's exports can be pooled
        // and told apart without names; per log how the learner reviewed (reviewMethods), an optional
        // question score (questionsCorrect/questionsTotal) and which kind of session logged it
        // (sessionKind: PLAN / EXTRA / TOPIC / AHEAD); per topic content-free size proxies (notesLength,
        // hasSource); and a fieldGuide, so the file explains itself to whoever -- or whatever -- reads it.
        // v13: reminder delivery. Every reminder alarm logs a REMINDER_FIRED event (when it was due, how late it came,
        // exact or not, Doze, battery saver, standby bucket, what it did), the Settings switch logs REMINDERS_ON/OFF,
        // and reminderHealth snapshots what decides whether a reminder can reach the learner. Two months on friends'
        // phones are the only way to see Doze and OEM battery managers over real days (docs/PILOT.md, D11).
        // v14: histories in saved order (historyOrder: by id, not time), APP_OPENED (a tap on a reminder, the alarm or
        // the widget) and RATING_CORRECTED (the answer a correction replaced), so a reminder can be followed to the review
        // it led to, and a corrected rating told from an original one.
        // v15: the day's load (DAILY_SNAPSHOT: what was due, how much was overdue and for how long, what the daily limit
        // held back, once a day, and who wrote it) and APP_VERSION (the first run of each build). Study is irregular, and
        // whether a year of it is keeping up is the first thing an analysis must see; the logs alone cannot rebuild it,
        // because the notification's "Not today" defers every due topic without naming them. Also TIME_ZONE (the zone
        // the phone counts its days in), SETTINGS_CHANGED (the daily limit, the target, the reminder time) and the
        // `upto` bound on RATING_CORRECTED (which predictions a correction recomputed, by saved order not the clock).
        // v16 (2026-10-09, the owner's redesign): per log the learner's optional minutes (studyMinutes) and when it was
        // saved (loggedAt) as against when it happened (reviewedAt, which can be an earlier day); REVIEW_DATE_CORRECTED;
        // the understanding question after Forgot; and the anchored rating definition (ratingDef=2 in REVIEW_FORECAST).
        // v17 makes the open-ended duration category explicit, including for restored v16 estimates.
        // v18 (2026-12-27): every event carries its id, the order it was saved in (the clock can go back), and the crash log
        // comes without the exceptions' messages, which can quote what the learner typed.
        root.put("exportVersion", 18)
        root.put("participantId", ResearchId.get(context))
        root.put("exportedAt", System.currentTimeMillis())
        root.put("appVersionName", com.example.BuildConfig.VERSION_NAME) // never goes stale on version bumps
        root.put("appVersionCode", com.example.BuildConfig.VERSION_CODE)
        root.put("scheduler", com.example.domain.srs.MedScheduler.CURRENT_MODEL.id)
        root.put("unitCount", units.size)
        root.put("reviewLogCount", logs.size)

        // THE TIME ZONE IS NOT OPTIONAL METADATA. FSRS-6 is fed elapsed time in whole LOCAL calendar
        // days, so `elapsedDays` on every log is a difference of local dates — it cannot be derived
        // from the UTC millisecond timestamps in this file without knowing which zone produced it.
        // An export analysed in the wrong zone will silently disagree with the app by up to a day on
        // every review. Due dates, by contrast, are elapsed-millisecond arithmetic; the two
        // conventions are deliberate and are documented in the policy block.
        val zone = java.util.TimeZone.getDefault()
        root.put("environment", JSONObject().apply {
            put("timeZoneId", zone.id)
            put("utcOffsetMinutesAtExport", zone.getOffset(System.currentTimeMillis()) / 60000)
            put("observesDaylightSaving", zone.useDaylightTime())
            put("localDateAtExport", java.time.LocalDate.now().toString())
            put("locale", java.util.Locale.getDefault().toLanguageTag())
            put("elapsedDaysConvention", "whole local calendar days (FSRS-6); fractional ms (FSRS-5, frozen)")
            put("dueDateConvention", "reviewedAt + intervalDays * 86400000 (elapsed ms, not calendar addition)")
        })

        // Device fingerprint: lets a missed-reminder report be correlated with OEM battery-killers
        // (Xiaomi/Huawei/Oppo/Vivo/Samsung) when several friends' exports are compared.
        root.put("device", JSONObject().apply {
            put("manufacturer", android.os.Build.MANUFACTURER)
            put("model", android.os.Build.MODEL)
            put("sdkInt", android.os.Build.VERSION.SDK_INT)
        })

        // Tail of the local crash log (written by the uncaught-exception handler) — a crash on a
        // friend's phone is otherwise invisible with no backend.
        val crashTail = runCatching {
            java.io.File(context.filesDir, "crash.log").takeIf { it.exists() }?.readText()?.let(::withoutMessages)?.takeLast(8000)
        }.getOrNull()
        root.put("lastCrashLog", crashTail ?: JSONObject.NULL)

        // What decides whether a reminder can reach the learner, read now: the same checks as Settings' Reminder
        // Health, plus the battery and standby state Android rations alarms by. With the REMINDER_FIRED events it
        // tells a phone that stopped reminding from a learner who stopped reviewing.
        root.put("reminderHealth", JSONObject().apply {
            com.example.notifications.ReminderTelemetry.healthSnapshot(context).forEach { (k, v) -> put(k, v ?: JSONObject.NULL) }
        })

        // Subject/system id → name maps, so exported unit ids are interpretable without the raw DB.
        root.put("subjects", JSONObject().apply { subjects.forEach { put(it.id.toString(), it.name) } })
        root.put("systems", JSONObject().apply { systems.forEach { put(it.id.toString(), it.name) } })

        root.put("settings", JSONObject().apply {
            put("language", sp.getString("app_language", "en"))
            put("dailyReviewLimit", com.example.domain.srs.MedScheduler.safeDailyLimit(sp.getFloat("daily_review_limit", 50f)))
            put("reminderHour", sp.getInt("reminder_hour", 20))
            put("reminderMinute", sp.getInt("reminder_minute", 0))
            // The retention actually in force is the USER setting (+0.03 for important topics) —
            // the constants alone would mislead analysis. Per-review truth is in each log's
            // desiredRetentionAtReview; this is the current global setting.
            put("userDesiredRetention", sp.getFloat("desired_retention", 0.90f).toDouble())
            put("defaultBaseRetention", com.example.domain.srs.MedScheduler.BASE_RETENTION)
            put("importantRetentionBonus", 0.03)
            put("policyVersion", com.example.domain.srs.MedScheduler.POLICY_VERSION)
            // Adherence context: whether reminders were even on, and the exam horizon (a deadline
            // changes study behavior — the analysis must be able to see it).
            put("dailyReminderEnabled", sp.getBoolean("daily_reminder", true))
            put("alarmModeEnabled", sp.getBoolean("alarm_enabled", false))
            put("alarmSilenced", sp.getBoolean("alarm_silenced", false))
            // Decorative BY DESIGN: the countdown never feeds the scheduler. Exported so analysis can
            // see the deadline the user was studying against, not because it changed any interval.
            put("examDate", sp.getLong("exam_date", 0L))
        })

        // The product-layer constants in force. An interval alone can't be judged without them: a
        // 5-day first review means one thing under a 5-day cap and another without it, and reading a
        // year-old export should not require digging out the matching source revision.
        root.put("policy", JSONObject().apply {
            put("version", com.example.domain.srs.MedScheduler.POLICY_VERSION)
            // The model that schedules NEW reviews, and the exact frozen weight vector it uses. A
            // retrained vector must ship a new id, or two different sets of weights would be pooled
            // under one name and the calibration numbers would silently stop meaning anything.
            put("memoryModel", com.example.domain.srs.MedScheduler.CURRENT_MODEL.id)
            put("parameterSetId", com.example.domain.srs.Fsrs6Parameters.DEFAULT_PARAMETER_SET_ID)
            put("legacyModelRetainedForReplay", com.example.domain.srs.MedScheduler.MemoryModel.FSRS_5.id)
            // Understanding is a separate clock now, not a multiplier on the memory interval.
            put("understandingIsSeparateClock", true)
            put("firstStudyMaxDays", com.example.domain.srs.MedScheduler.FIRST_STUDY_MAX_DAYS)
            put("relearnStepDays", com.example.domain.srs.MedScheduler.RELEARN_STEP_DAYS)
            put("minIntervalDays", com.example.domain.srs.MedScheduler.MIN_INTERVAL_DAYS)
            put("understandingPartialFactor", com.example.domain.srs.MedScheduler.UNDERSTANDING_PARTIAL_FACTOR)
            put("understandingConfusedFactor", com.example.domain.srs.MedScheduler.UNDERSTANDING_CONFUSED_FACTOR)
            // The value ACTUALLY in force, not the legacy HIGH_YIELD_RETENTION constant: the real
            // target is the user's own setting + 0.03 capped at 0.97, so exporting a fixed 0.93
            // would describe a policy no review was ever scheduled under.
            put("baseRetentionInForce", com.example.domain.srs.MedScheduler.effectiveRetention(false))
            put("highYieldRetentionInForce", com.example.domain.srs.MedScheduler.effectiveRetention(true))
            put("highYieldRetentionBonus", 0.03)
            put("examDateAffectsScheduling", false)
            // The key-point cap applied to logs that carry a score (keyPointsTotal >= 1), all written before
            // v11. Retired since: new reviews are never capped.
            put("keyPointRatingCeiling", "retired 2026-09-23; before that, all recalled: any rating; at least half: up to Hard; fewer: Forgot")
            put("dailyLimitIsPerDay", true)
            // The weight set scheduling NEW reviews: 0 = the published defaults named by parameterSetId above.
            put(
                "activeParameterSetId",
                parameterSets.lastOrNull { it.status == com.example.data.local.entity.MemoryParameterSetEntity.ACTIVE }?.id ?: 0L,
            )
            // What Fsrs6Optimizer.fitAndValidate actually does: the history cut in time into FOLDS + 1 chunks,
            // each of the last FOLDS predicted by a fit on the reviews before it. It used to say "held-out
            // later 20%", which described an earlier single-split gate.
            put(
                "personalModelGate",
                "${com.example.domain.srs.Fsrs6Optimizer.FOLDS} time-series folds (each later chunk predicted by a fit on earlier reviews), " +
                    "paired per-review log loss, one-sided z >= ${com.example.domain.srs.Fsrs6Optimizer.ACCEPT_Z}; and, refitted on " +
                    "everything, its first ratings keep their order and it does not lengthen this learner's intervals against the " +
                    "defaults (geometric mean of the next intervals' ratios at most 1)",
            )
        })

        // Every attempt to fit the memory model to this learner, adopted or not, with the held-out evidence
        // it was judged on. Weights are model parameters, not user content.
        root.put("memoryParameterSets", JSONArray().apply {
            for (s in parameterSets) put(JSONObject().apply {
                put("id", s.id); put("createdAt", s.createdAt); put("status", s.status)
                put("weights", JSONArray().apply { com.example.domain.srs.Fsrs6Optimizer.decode(s.weights)?.forEach { put(it) } })
                put("comparedWithSetId", s.comparedWithSetId); put("availableReviews", s.availableReviews)
                put("trainReviews", s.trainReviews); put("testReviews", s.testReviews)
                put("currentLogLoss", s.currentLogLoss); put("candidateLogLoss", s.candidateLogLoss)
                put("currentRmseBins", s.currentRmseBins); put("candidateRmseBins", s.candidateRmseBins)
                put("currentAuc", s.currentAuc); put("candidateAuc", s.candidateAuc); put("zScore", s.zScore)
                put("activatedAt", s.activatedAt ?: JSONObject.NULL); put("retiredAt", s.retiredAt ?: JSONObject.NULL)
            })
        })

        // Everything above is small; stream it out, then the long arrays record by record.
        val w = JsonStreams.writer(out)
        w.beginObject()
        root.keys().forEach { k -> w.name(k); w.jsonValue(root.opt(k)) }

        w.name("studyUnits").beginArray()
        for (u in units) {
            w.jsonValue(JSONObject().apply {
                put("id", u.id)
                put("studyType", u.studyType)
                put("subjectId", u.subjectId ?: JSONObject.NULL)
                put("systemId", u.systemId ?: JSONObject.NULL)
                put("highYield", u.highYield)
                put("state", u.state)
                put("stability", u.stability)
                put("difficulty", u.difficulty)
                put("currentIntervalDays", u.currentIntervalDays)
                put("reviewCount", u.reviewCount)
                put("lapseCount", u.lapseCount)
                put("createdAt", u.createdAt)
                put("studiedAt", u.studiedAt)
                put("lastReviewedAt", u.lastReviewedAt ?: JSONObject.NULL)
                put("nextReviewAt", u.nextReviewAt)
                put("archived", u.archived)
                // v5 honest scheduling: modelDueAt vs deferredUntil is what lets the analysis tell
                // "the science said X" apart from "the user moved it to Y".
                put("modelDueAt", u.modelDueAt)
                put("deferredUntil", u.deferredUntil ?: JSONObject.NULL)
                put("deletedAt", u.deletedAt ?: JSONObject.NULL)
                put("understandingDueAt", u.understandingDueAt ?: JSONObject.NULL)
                put("memoryModel", u.memoryModel)
                put("hasRecallPrompt", !u.recallPrompt.isNullOrBlank())
                put("keyPointCount", com.example.domain.srs.KeyPoints.parse(u.keyPoints).size)
                put("parameterSetId", u.parameterSetId)
                // Size proxies without content: how much the learner wrote down, and whether a source is named.
                put("notesLength", u.notes?.trim()?.length ?: 0)
                put("hasSource", !u.source.isNullOrBlank())
                put("titleLength", u.title.trim().length)
            })
        }
        w.endArray()

        // ADHERENCE: when was this review actually DUE, and how late was it answered?
        // Nothing stores that directly, but it is exactly reconstructable: a review answers the date
        // set by the previous review (its reviewedAt + the interval it granted), and the first rating
        // answers the topic's study date. Without this the export cannot distinguish "the scheduler
        // chose a bad interval" from "the user answered eleven days late", which is THE question when
        // judging scheduling quality. Derived here rather than stored, so it also covers old history.
        val unitStudiedAt = units.associate { it.id to it.studiedAt }
        val scheduledForByLog = HashMap<Long, Long>(logs.size)
        for ((unitId, unitLogs) in logs.groupBy { it.studyUnitId }) {
            var dueAt = unitStudiedAt[unitId]
            for (l in unitLogs.sortedWith(REVIEW_HISTORY_ORDER)) {
                if (dueAt != null) scheduledForByLog[l.id] = dueAt
                dueAt = l.reviewedAt + (l.nextIntervalDays * 86400000.0).toLong()
            }
        }

        // How many times the user moved this topic's date between the previous review and this one.
        // The event log already records every such action; joining them here means the analysis does
        // not have to reimplement the join (and get it subtly wrong).
        val deferralTypes = setOf("PROCRASTINATE", "PROCRASTINATE_ALL", "REDISTRIBUTE")
        // Sorted event times per topic, plus the bulk actions (no unit id: they moved the topics due at the time, below),
        // each found in a window by binary search. The old join scanned every event for every review: fine for a pilot,
        // but on a multi-year history (~20k reviews, ~20k events) it took seconds of phone time.
        val deferrals = events.filter { it.type in deferralTypes }
        val unitDeferralTimes = deferrals.filter { it.unitId != null }.groupBy({ it.unitId!! }, { it.at })
            .mapValues { (_, times) -> times.sorted() }
        fun countIn(sorted: List<Long>, from: Long, to: Long): Int {
            if (sorted.isEmpty() || from > to) return 0
            // First index with time >= from, and first index with time > to: the count of [from, to].
            fun firstAtLeast(t: Long): Int {
                var lo = 0; var hi = sorted.size
                while (lo < hi) { val mid = (lo + hi) ushr 1; if (sorted[mid] < t) lo = mid + 1 else hi = mid }
                return lo
            }
            val upper = if (to == Long.MAX_VALUE) sorted.size else firstAtLeast(to + 1)
            return upper - firstAtLeast(from)
        }
        // A bulk action moved only the topics it applied to: the notification's "Not today" every RATED topic due by the end
        // of its day (StudyUnitDao.procrastinateAllDue), "Spread out" (no longer offered) overdue reviews. It used to count
        // for every review whose window held it, so a topic due days later, or not rated yet, was flagged deferred and its
        // on-time review left out of the adherence analysis (a production review, 2026-10-10). It counts now only after a
        // review, and only when the date that review set (scheduledForAt, the memory date) had come by then, or when that
        // review left understanding to repair (Partial, Confused): its earlier repair date is not in the log.
        val bulkDeferrals = deferrals.filter { it.unitId == null }.sortedBy { it.at }
        fun bulkMoved(e: com.example.data.local.entity.EventLogEntity, previous: com.example.data.local.entity.ReviewLogEntity, dueAt: Long?): Boolean {
            if (previous.understandingRating == "Partial" || previous.understandingRating == "Confused" || dueAt == null) return true
            return if (e.type == "REDISTRIBUTE") dueAt < com.example.ui.today.DayBounds.startOf(e.at)
            else dueAt <= com.example.ui.today.DayBounds.endOf(e.at)
        }
        val deferralsByLog = HashMap<Long, Int>(logs.size)
        for ((unitId, unitLogs) in logs.groupBy { it.studyUnitId }) {
            val ordered = unitLogs.sortedWith(REVIEW_HISTORY_ORDER)
            var windowStart = unitStudiedAt[unitId] ?: 0L
            var previous: com.example.data.local.entity.ReviewLogEntity? = null
            val ownTimes = unitDeferralTimes[unitId].orEmpty()
            for (l in ordered) {
                val prev = previous
                val bulk = if (prev == null || bulkDeferrals.isEmpty() || windowStart > l.reviewedAt) 0 else {
                    // The bulk actions in [windowStart, reviewedAt], found by binary search, then checked one by one.
                    var lo = 0; var hi = bulkDeferrals.size
                    while (lo < hi) { val mid = (lo + hi) ushr 1; if (bulkDeferrals[mid].at < windowStart) lo = mid + 1 else hi = mid }
                    var n = 0
                    var i = lo
                    while (i < bulkDeferrals.size && bulkDeferrals[i].at <= l.reviewedAt) {
                        if (bulkMoved(bulkDeferrals[i], prev, scheduledForByLog[l.id])) n++
                        i++
                    }
                    n
                }
                deferralsByLog[l.id] = bulk + countIn(ownTimes, windowStart, l.reviewedAt)
                windowStart = l.reviewedAt
                previous = l
            }
        }

        w.name("reviewLogs").beginArray()
        for (l in logs) {
            w.jsonValue(JSONObject().apply {
                put("id", l.id) // join key: STUDY_ACTION events carry the log id in `detail`
                val scheduledFor = scheduledForByLog[l.id]
                put("scheduledForAt", scheduledFor ?: JSONObject.NULL)
                // HONESTY ABOUT PROVENANCE. scheduledForAt is RECONSTRUCTED (previous review +
                // the interval it granted), not recorded at the time. That reconstruction is exact
                // only when nothing moved the date in between. If the user deferred, redistributed
                // the backlog, or the understanding clock pulled the topic in early, the real
                // scheduled date was different — and daysLate would then blame the learner (or the
                // model) for a date neither of them chose. This counts the user-initiated moves that
                // landed in the window, so an analysis can discard or down-weight those rows instead
                // of trusting a number that looks precise.
                put("scheduledForAtSource", "reconstructed")
                put("deferralsBeforeThisReview", deferralsByLog[l.id] ?: 0)
                // Negative = answered EARLY (cramming ahead), positive = answered late.
                put(
                    "daysLate",
                    if (scheduledFor == null) JSONObject.NULL
                    else (l.reviewedAt - scheduledFor) / 86400000.0
                )
                put("studyUnitId", l.studyUnitId)
                put("reviewedAt", l.reviewedAt)
                put("memoryRating", l.memoryRating)
                put("understandingRating", l.understandingRating)
                put("previousIntervalDays", l.previousIntervalDays)
                put("nextIntervalDays", l.nextIntervalDays)
                put("previousState", l.previousState)
                put("nextState", l.nextState)
                put("retrievabilityAtReview", l.retrievabilityAtReview)
                put("elapsedDays", l.elapsedDays)
                put("logType", l.logType) // FIRST_STUDY rows are difficulty answers, not recall grades
                put("initialDifficulty", l.initialDifficulty ?: JSONObject.NULL)
                put("reviewDurationMs", l.reviewDurationMs)
                put("wasImportantAtReview", l.wasImportantAtReview)
                put("desiredRetentionAtReview", l.desiredRetentionAtReview)
                put("schedulerVersion", l.schedulerVersion)
                put("schedulerPolicyVersion", l.schedulerPolicyVersion)
                put("understandingFactorAtReview", l.understandingFactorAtReview)
                put("calibrationScaleAtReview", l.calibrationScaleAtReview)
                put("keyPointsTotal", l.keyPointsTotal)
                put("keyPointsRecalled", l.keyPointsRecalled)
                put("parameterSetId", l.parameterSetId)
                put("reviewMethods", JSONArray().apply {
                    com.example.domain.model.ReviewMethod.decode(l.reviewMethods).forEach { put(it.name) }
                })
                put("questionsCorrect", l.questionsCorrect)
                put("questionsTotal", l.questionsTotal)
                put("sessionKind", l.sessionKind ?: JSONObject.NULL)
                put("studyMinutes", l.studyMinutes)
                put("studyMinutesCensored", l.studyMinutes == com.example.domain.model.StudyMinutes.OPEN_ENDED)
                put("loggedAt", l.loggedAt)
            })
        }
        w.endArray()

        // SELF-CHECK. The export states where the database disagrees with itself, so a problem is
        // visible in the file rather than having to be suspected and hunted for. Every one of these
        // is an invariant the app is supposed to maintain; a non-empty list is a bug report, not a
        // statistic. Deliberately descriptive — it never repairs anything, because a silent repair
        // would destroy the evidence of whatever caused it.
        val issues = JSONArray()
        fun flag(kind: String, unitId: Long?, detail: String) {
            issues.put(JSONObject().apply {
                put("kind", kind); put("unitId", unitId ?: JSONObject.NULL); put("detail", detail)
            })
        }
        val logsByUnit = logs.groupBy { it.studyUnitId }
        val unitIdSet = units.map { it.id }.toSet()
        val usableSetIds = parameterSets
            .filter { it.status != com.example.data.local.entity.MemoryParameterSetEntity.REJECTED }
            .mapTo(HashSet()) { it.id } + 0L
        for (l in logs) {
            if (l.studyUnitId !in unitIdSet) flag("ORPHAN_LOG", l.studyUnitId, "log ${l.id} references a topic not in this export")
            if (!(l.questionsCorrect == -1 && l.questionsTotal == -1) &&
                !com.example.domain.model.QuestionScore.isValid(l.questionsCorrect, l.questionsTotal)
            ) flag("BAD_QUESTION_SCORE", l.studyUnitId, "log ${l.id} has ${l.questionsCorrect}/${l.questionsTotal}")
            if (!com.example.domain.model.StudyMinutes.isValid(l.studyMinutes))
                flag("BAD_STUDY_MINUTES", l.studyUnitId, "log ${l.id} has ${l.studyMinutes} minutes")
            if (l.parameterSetId !in usableSetIds) flag("UNKNOWN_PARAMETER_SET", l.studyUnitId, "log ${l.id} names weight set ${l.parameterSetId}")
        }
        for (u in units) {
            if (u.parameterSetId !in usableSetIds) flag("UNKNOWN_PARAMETER_SET", u.id, "topic names weight set ${u.parameterSetId}")
        }
        for (u in units) {
            val mine = logsByUnit[u.id].orEmpty().sortedWith(REVIEW_HISTORY_ORDER)
            // A graded review is the first log plus every non-FIRST_STUDY log; later FIRST_STUDY rows
            // are re-encoding exposures (post-merge) and must not be counted as retrievals.
            val graded = mine.filterIndexed { i, log -> i == 0 || log.logType != "FIRST_STUDY" }
            if (graded.isNotEmpty() && u.reviewCount != graded.size) {
                flag("REVIEW_COUNT_MISMATCH", u.id, "row says ${u.reviewCount}, history has ${graded.size}")
            }
            val lapses = graded.count { it.memoryRating == "Forgot" }
            if (graded.isNotEmpty() && u.lapseCount != lapses) {
                flag("LAPSE_COUNT_MISMATCH", u.id, "row says ${u.lapseCount}, history has $lapses")
            }
            if (!u.stability.isFinite() || u.stability <= 0.0) flag("BAD_STABILITY", u.id, "stability=${u.stability}")
            if (!u.difficulty.isFinite() || u.difficulty !in 1.0..10.0) flag("BAD_DIFFICULTY", u.id, "difficulty=${u.difficulty}")
            // nextReviewAt must be the earlier of the two clocks unless the USER moved it.
            val expectedEffective = listOfNotNull(u.modelDueAt.takeIf { it > 0L }, u.understandingDueAt).minOrNull()
            if (u.deferredUntil == null && expectedEffective != null && u.nextReviewAt != expectedEffective) {
                flag("CLOCK_DISAGREEMENT", u.id, "nextReviewAt=${u.nextReviewAt} but min(model,understanding)=$expectedEffective")
            }
            if (u.deferredUntil != null && u.nextReviewAt != u.deferredUntil) {
                flag("DEFERRAL_DISAGREEMENT", u.id, "deferredUntil=${u.deferredUntil} but nextReviewAt=${u.nextReviewAt}")
            }
            // A row's model must own its newest log, or a stability is being read on the wrong curve.
            val newestModel = mine.lastOrNull()?.schedulerVersion?.takeIf { it.isNotBlank() }
            if (newestModel != null && u.memoryModel == "FSRS-6" && newestModel == "FSRS-5") {
                flag("MODEL_OWNERSHIP", u.id, "row is FSRS-6 but its newest log was written by FSRS-5")
            }
            if (mine.count { it.logType == "FIRST_STUDY" } > 1 && mine.firstOrNull()?.logType != "FIRST_STUDY") {
                flag("SEED_ORDERING", u.id, "multiple FIRST_STUDY rows and the earliest log is not one of them")
            }
        }
        w.name("consistency")
        w.jsonValue(JSONObject().apply {
            put("checkedUnits", units.size)
            put("checkedLogs", logs.size)
            put("issueCount", issues.length())
            put("issues", issues)
            put(
                "note",
                "Each entry is a violated invariant, i.e. a bug. Empty is the expected result. " +
                    "Counts are compared against replayable history, never repaired here.",
            )
        })

        w.name("eventLogs").beginArray()
        for (e in events) {
            w.jsonValue(JSONObject().apply {
                put("id", e.id)
                put("at", e.at)
                put("type", e.type)
                put("unitId", e.unitId ?: JSONObject.NULL)
                put("detail", e.detail ?: JSONObject.NULL)
            })
        }
        w.endArray()
        w.name("fieldGuide")
        w.jsonValue(fieldGuide())
        w.endObject()
        w.flush()
    }
}
