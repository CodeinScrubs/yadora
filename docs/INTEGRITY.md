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

## Restore admission limits

`BackupInput` applies the following limits before the safety copy or the replacement transaction.
The app reads plain UTF-8 JSON. Each known record and the settings block must have scalar fields.
Automatic backups and pre-restore safety copies use the same row and text limits. An oversized
snapshot must leave the previous recovery copy in place. A manual export can still save a complete
archive. Settings warns that this build cannot restore it and keeps the last successful backup date.

Read IDs, counts, timestamps, integer settings and the format version as exact JSON integers.
Equivalent forms such as `20.0` are valid. Reject fractional values, overflow and quoted numbers.
Reject duplicate keys, repeated sections, invalid references and trailing documents. An event can
legitimately reference a topic that was permanently purged.

| Resource | Maximum |
|---|---:|
| Input bytes | 512 MiB |
| Depth, including skipped fields | 12 |
| Sections / fields per row / characters per key | 64 / 128 / 128 |
| Subjects / collections / parameter sets | 4,096 each |
| Topics / review rows / events | 20,000 / 100,000 / 200,000 |
| Notes, recall prompt, source or event detail | 131,072 UTF-16 units per field |
| Other text fields | 16,384 UTF-16 units per field |
| Weighted aggregate | 96 MiB |

Aggregate admission charges two bytes per UTF-16 unit, plus 256 bytes per category or event,
896 per topic, 768 per review and 384 per parameter set. The first limit reached ends the import.
The synthetic two-year round trip includes 2,432 topics, 26,033 reviews and 52,085 events.
The combined limit can reject a larger legitimate backup. It is a heuristic for retained data,
not a measured upper bound for runtime memory. Keep the original file on failure.

Before closing the low-memory validation, record the OS, heap class, peak Java heap and process memory
during a cold import of the two-year fixture and near-limit generated files on a small physical device.
Verify source and restored records, settings and the previous safety copy on failed imports. If there
is insufficient headroom, prefer staging and validating in a temporary database before replacement.
Do not raise the cap based only on desktop measurements.

## Regression checks

Run the Gradle and Python steps in [Android CI](../.github/workflows/android-ci.yml) with JDK 21.
Use newly generated fixtures. Check that every eligible log was replayed, all three mismatch counts
are zero and no snapshot was malformed. The quality of a learner's memory is a separate research
question. See [the synthetic checks](SENSITIVITY.md) for assumptions and proposed prospective tests.
