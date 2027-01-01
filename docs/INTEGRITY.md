# Review, model and restore invariants

## History order

A review ID is its position in the saved sequence. A clock rollback, a corrected date, a shared
timestamp or a change in time zone does not move a row. The contract applies across a merge too.
The study date and the save time answer separate questions. The original save time is unavailable on
some older records.

| Consumer | Contract |
|---|---|
| Topic history | `ReviewLogDao.getLogsForUnit` displays descending saved IDs. |
| Projection, correction, streak, split suggestion, undo and training | `getLogsForUnitOnce` returns ascending IDs. `REVIEW_HISTORY_ORDER` also applies when grouping rows read in bulk. The latest undo candidate has the largest ID. |
| Merge | Reassign the existing IDs, preserving relative save order. Later first-study rows are exposures. They do not earn another graded review. |
| Progress totals and date ranges | `getLogsSince` uses entered timestamps and breaks ties by ID. Calendar statistics need dates. |
| Full backup and research export | `getAllLogsOnce` enumerates across topics by timestamp then ID. Keep the IDs. When reconstructing one topic, group by topic and replay by ID. |
| Research export and `RecomputedPredictions` | Events are read in saved order (ID), exported with their ID since v18. A correction marks predictions of the topic it was made on and, if that topic was merged LATER, of the topic its logs moved to. A copy restored from the trash and corrected afterwards has a history of its own. |
| Correction picker | The chosen timestamp must be strictly between its saved neighbours and no later than now. If that is impossible the UI explains why and still permits rating-only corrections. The repository checks again in its transaction. |

## Model ownership

- The authoritative registry lives in Room. A refit trains outside the write transaction and verifies
  the input identity again before recording its result. A new fit becomes active for scheduling on the
  next refresh. An in-progress rating keeps its captured model.
- `refreshMemoryModel` reads, validates, retires and publishes under Room's writer transaction.
  When recalibrating, it computes the scale for the selected set before publishing. Disabling
  personalization retires the set and refreshes in the same transaction.
- `MedScheduler.snapshot()` returns one immutable configuration. Registry and parameter arrays are
  defensively copied. Settings changes use a synchronized replacement that preserves the rest of the
  configuration. The lock covers no I/O. Use one snapshot for a calculation spanning several reads.
- The rating screen projects with the captured active set. Preview and commit use its retention,
  calibration and weights. A changed active set or a replaced library invalidates the preview.
  The learner can inspect the updated date and save again. A pure replay uses the values stored on each log.
- Restore and delete invalidate the library identity even if the next library reuses the same IDs.
  Model history for a retired set remains available until the library is replaced.

## Backups and restore

**Writing is never refused.** An automatic backup, "Back up now", a manual export and the safety copy before a restore
always hold the whole library, whatever its size. A file this phone could not restore is still a complete backup, and
restores on a phone with more memory; Settings says so after a manual export. From 2026-12-12 to 2026-12-22 writing
shared the restore's limits, and those were one fixed number for every phone (96 MiB at two bytes a character, 768 per
review and 256 per event). By that count a review costs about 2.4 KB, so the learner's own library would have reached
it at about 40,000 reviews, after one to three years of study, and from then on neither the automatic backup nor the
safety copy was written and nothing restored.

**A restore replaces the library only at the very end.** In order:

1. The current library is written to `last_before_restore_backup.json.tmp`. If that fails, nothing else happens.
2. The file is read record by record and validated in full.
3. The copy from step 1 takes the place of the last safety copy (an atomic move; the earlier one is set aside until
   step 4 is through), so a file that turns out to be damaged or too large costs neither the library nor that copy.
4. The database is replaced in one transaction. It first checks that the library is still the one step 1 copied: a
   review saved from a notification while the file was being read would be in neither the copy nor the new library. If
   it changed, nothing is replaced, the earlier safety copy goes back, and the learner is asked to try again.
5. The settings are written.

**Undo.** While a safety copy exists, Settings offers "Bring back the library from before the last restore": the copy is restored like any other file, and
the library it replaces becomes the new copy, so the undo can itself be undone. "Delete all data" removes the copy.

**Every field the app writes must be there** in a current file (format 10; `BackupSchema`, pinned to the writer by
`RestoreSafetyTest`). A missing or wrong-kind field used to fall back to a default, so a damaged file restored as a
library that looked right and was not. Older formats keep their defaults, because their writers left those fields out. A
file without a single topic is refused: "Delete all data" is the way to an empty library. A setting of the wrong kind
goes back to the app's default instead of keeping this phone's own value.

The copy comes first so that the current library and the file's are never in memory together.

**Reading is limited by the phone's memory** (`BackupInput.Limits`). A restore may fill a share of the heap Android
gives the app (`BackupInput.heapBudget`). Each text is charged the way Android stores it, one byte a character for ASCII
and two for anything else, plus 40; each row its object and its place in the id checks: 480 bytes a topic, 360 a review,
160 an event, 256 a category or weight set. The few words every review repeats are kept once. There are no limits on row
counts: the budget covers them.

Measured on 2026-12-22 on an Android 8.0 emulator with the app's memory set to each size (`RestoreMemoryTest`, a generated
library of nine reviews a topic and two events a review, restored over itself; one run each):

| App memory | Library | File | Outcome | Most memory in use |
|---:|---:|---:|---|---:|
| 128 MB | 10,000 reviews | 14 MB | restored in 9 s | 28 MB |
| 128 MB | 54,000 reviews | 75 MB | restored in 49 s | 127 MB |
| 128 MB | 56,000 reviews | 78 MB | restored in 77 s, garbage collection forced | 112 MB |
| 128 MB | 64,000 reviews | 90 MB | refused in 58 s, library unchanged | 115 MB |
| 256 MB | 100,000 reviews | 140 MB | restored in 93 s | 237 MB |
| 256 MB | 115,000 reviews | 162 MB | restored in 135 s | 254 MB |

"Most in use" counts garbage not yet collected, except in the row that forces collection: there 112 of 128 MB is what
the restore really holds, close to the largest file it accepts. The emulator's times say nothing about a phone's. The
export's own answer ("this phone may not have enough memory to restore it") matched the restore in every row. If memory
runs out all the same, the restore reports the file as too large and the library is untouched.

Run it on an emulator only; it replaces the library:

```
adb -s <emulator> shell am instrument -w -e class com.example.RestoreMemoryTest -e reviews 56000 com.yadora.app.test/androidx.test.runner.AndroidJUnitRunner
```

The other checks:

| Resource | Maximum |
|---|---:|
| Input bytes | 512 MiB |
| The learner's own text in one topic, as UTF-8 | 1,500,000 bytes (a file's record may hold 4,096 more, for the words the app adds) |
| Depth, including skipped fields | 12 |
| Sections / fields per row / characters per key | 64 / 128 / 128 |

The record limit is SQLite's, not the memory's: Android reads rows through a 2 MB window, and a row past it crashes every
screen that lists topics. The Add and Edit screen refuses to save such a topic, with a message, for the same reason, and
so does a merge whose combined text would pass the limit: whatever the app can store, its backup can restore.

Read IDs, counts, timestamps and the format version as exact JSON integers. Equivalent forms such as
`20.0` are valid. Reject fractional values, overflow and quoted numbers. A setting follows the same test but costs only
itself: a whole-number setting that fails it goes to its default, and it never wraps into another value. Reject duplicate keys, repeated sections,
invalid references and trailing documents. An event can legitimately reference a topic that was permanently purged.

A topic must have at least as many history rows as reviews it counts. Compare with ALL its rows, not only the graded
ones: until 2026-09-27 a merge added the copies' counts up, first studies included, and a library that still holds such
a topic must restore.

## Regression checks

Run the Gradle and Python steps in [Android CI](../.github/workflows/android-ci.yml) with JDK 21.
Use newly generated fixtures. Check that every eligible log was replayed, all three mismatch counts
are zero and no snapshot was malformed. The quality of a learner's memory is a separate research
question. See [the synthetic checks](SENSITIVITY.md) for assumptions and proposed prospective tests.
