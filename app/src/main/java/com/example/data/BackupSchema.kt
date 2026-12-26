package com.example.data

import org.json.JSONObject

/**
 * What every record of a CURRENT backup holds: each field [BackupManager] writes, its kind, and whether it may be null.
 *
 * The reader fills a missing field with a default, because older formats did not have all of them. In a file that says it
 * is version 10 a missing field is damage, and the default used to hide it: a topic without its `reviewCount` restored as
 * never rated, one without its `memoryModel` as FSRS-5 with an FSRS-6 stability, one without its `title` as a blank row
 * (an outside audit ran all three, 2026-12-27). So a file from [SINCE] on is held to what its writer always wrote.
 * `RestoreSafetyTest` pins this list against the writer. A field a later format adds must be required from that
 * format's version on, never from [SINCE].
 */
internal object BackupSchema {
    const val SINCE = 10

    /** The sections a current file always has. Its settings stay optional: a file without them keeps the phone's own. */
    val SECTIONS = setOf("subjects", "systems", "studyUnits", "reviewLogs", "memoryParameterSets", "eventLogs")

    private class Field(val name: String, val nullable: Boolean, val matches: (Any) -> Boolean)

    private fun numbers(vararg names: String) = names.map { Field(it, false) { v -> v is Number } }
    private fun texts(vararg names: String) = names.map { Field(it, false) { v -> v is String } }
    private fun flags(vararg names: String) = names.map { Field(it, false) { v -> v is Boolean } }
    private fun numbersOrNull(vararg names: String) = names.map { Field(it, true) { v -> v is Number } }
    private fun textsOrNull(vararg names: String) = names.map { Field(it, true) { v -> v is String } }

    private val category = numbers("id", "createdAt") + texts("name") + textsOrNull("colorHex")

    private val records: Map<String, List<Field>> = mapOf(
        "subjects" to category,
        "systems" to category,
        "studyUnits" to numbers(
            "id", "difficulty", "stability", "retrievability", "createdAt", "updatedAt", "studiedAt", "nextReviewAt",
            "currentIntervalDays", "reviewCount", "lapseCount", "modelDueAt", "parameterSetId",
        ) + texts("title", "studyType", "state", "memoryModel") + flags("highYield", "archived") +
            numbersOrNull("subjectId", "systemId", "lastReviewedAt", "deferredUntil", "deletedAt", "understandingDueAt") +
            textsOrNull("recallPrompt", "notes", "source", "keyPoints"),
        "reviewLogs" to numbers(
            "id", "studyUnitId", "reviewedAt", "previousIntervalDays", "nextIntervalDays", "retrievabilityAtReview",
            "elapsedDays", "reviewDurationMs", "wasImportantAtReview", "desiredRetentionAtReview",
            "understandingFactorAtReview", "calibrationScaleAtReview", "keyPointsTotal", "keyPointsRecalled",
            "parameterSetId", "questionsCorrect", "questionsTotal", "studyMinutes", "loggedAt",
        ) + texts(
            "memoryRating", "understandingRating", "previousState", "nextState", "logType", "schedulerVersion",
            "schedulerPolicyVersion",
        ) + textsOrNull("initialDifficulty", "reviewMethods", "sessionKind"),
        "memoryParameterSets" to numbers(
            "id", "createdAt", "comparedWithSetId", "availableReviews", "trainReviews", "testReviews", "currentLogLoss",
            "candidateLogLoss", "currentRmseBins", "candidateRmseBins", "currentAuc", "candidateAuc", "zScore",
        ) + texts("status", "weights") + numbersOrNull("activatedAt", "retiredAt"),
        "eventLogs" to numbers("id", "at") + texts("type") + numbersOrNull("unitId") + textsOrNull("detail"),
    )

    /** Every field a record of [section] holds, for the test that compares this list with the writer. */
    fun fields(section: String): Set<String> = records.getValue(section).mapTo(HashSet()) { it.name }

    /** The first field of [row] that is missing or of the wrong kind; null when the record is whole. */
    fun damagedField(section: String, row: JSONObject): String? = records[section]?.firstOrNull { f ->
        val value = row.opt(f.name)
        when {
            value == null -> true
            value == JSONObject.NULL -> !f.nullable
            else -> !f.matches(value)
        }
    }?.name
}
