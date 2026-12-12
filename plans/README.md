# Implementation Plans

> **Historical archive:** these implementation plans describe work completed against an earlier repository state. They are retained for provenance only; do not execute them as current instructions. Check the current source, CI and issues before acting. The paths, snippets and product assumptions below may be obsolete.


The project had **no version control** when these plans were written, so plans
002–005 use file-excerpt drift checks and reference "plan 001's commit" as their
baseline. **Run plan 001 first** — it establishes git; then record its commit SHA
here so the later drift checks work:

- Plan 001 baseline commit SHA: `92425b3`

## Execution order & status

| Plan | Title | Priority | Effort | Depends on | Status |
|------|-------|----------|--------|------------|--------|
| 001  | Establish version control (git init + baseline commit) | P1 | S | — | DONE (`92425b3`) |
| 002  | Extract & test `MedScheduler.priorityScore()` (dedup queue formula) | P1 | S | 001 | DONE (`539c940`) |
| 003  | Log swallowed topic-save exceptions to `crash.log` | P2 | S | 001 | DONE (`b7fbe37` — Logcat path 2B; crash.log integration deferred) |
| 004  | Add `CLAUDE.md` (build commands + settled decisions) | P2 | S | 001 | DONE (`e721407`) |
| 005  | Extract & test Today due-bucket + overdue-redistribution logic | P2 | M | 002 | DONE (`ca15146`) |

Status values: TODO | IN PROGRESS | DONE | BLOCKED (with one-line reason) | REJECTED (with one-line rationale)

## Dependency notes

- **001 is foundational**: every other plan's drift check diffs against its commit.
  Do it first (it takes minutes and protects everything else).
- 002 → 005: plan 005's redistribution planner calls `MedScheduler.priorityScore`,
  which plan 002 creates. 005 STOPs if 002 hasn't landed.
- 003 and 004 are independent of each other and of 002/005; they only need 001.
- Recommended sequence: **001 → 002 → 003 → 004 → 005**.

## What these came from

A `standard`-depth advisor audit (correctness, tech-debt, tests, DX, direction).
The selected findings:

- **#1 duplicated priority formula** → plan 002 (drift risk + first queue coverage)
- **#2 no version control** → plan 001 (catastrophic-loss protection)
- **#3 untested product-scheduling logic** → plan 005 (categorization + spread math)
- **#4 silent save-error swallow** → plan 003 (observability on the no-backend app)
- **#6 no CLAUDE.md** → plan 004 (stops every AI session re-litigating settled calls)

## Findings considered and NOT turned into plans

- **#5 god-object screen files** (SettingsScreen 1014 lines, ReviewSessionScreen
  875, etc.): real, but MED-risk churn with no regression coverage today. Best done
  AFTER plan 005 provides a tested seam. Revisit as a follow-up; not planned yet.
- **`MedScheduler.userRetention` global mutable `var`**: considered and rejected —
  it's `@Volatile` and correctly synced at all three write sites (startup, settings,
  restore), so it works despite the smell. Not worth a plan.
- **`GreetingScreenshotTest` asserts nothing**: low value (records a screenshot,
  no golden comparison), but harmless. Not worth a plan.
- **Duplicated `endOfToday()` day-boundary helpers** across receivers/VM: minor;
  fold into a shared helper only if that area is touched again.

## Direction options (for the maintainer to weigh — not scheduled)

Raised in the audit, not turned into plans (they're product decisions):

1. **Turn collected data into an in-app insight** — `reviewDurationMs` + retention
   calibration are already stored but only leave via JSON export; a data-driven
   "your recall is running hotter than target" nudge on Progress is the adjacent
   step.
2. **Scheduled auto-backup** — `BackupManager` is versioned + round-trip-tested,
   but backup is fully manual; a WorkManager export to a user-chosen folder closes
   the single-device data-loss gap.
3. **Decide the dormant `studyType`/`systemId`/Subject columns** — kept in schema
   but UI-removed; either build the Subjects/Systems organization feature the
   schema already supports, or formally drop them. A fork worth settling before
   Play launch.
