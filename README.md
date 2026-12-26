# Yadora

A spaced-review **topic scheduler** for students (Persian: یادورا) — Android, Kotlin + Jetpack Compose, fully offline, no account or backend.

You log a topic after studying it and rate how difficult it was and how well you understood it — right away, or later from Today. When it is due, you review it however you like (questions, notes, a lecture, a video) and rate how much you still remembered when you came back to it. An **FSRS-6** memory model — conformance-tested against the reference implementation, py-fsrs 6.3.2 — turns those ratings into an adaptive next review date. Understanding runs on a separate, shorter repair clock, so a shaky understanding brings a topic back sooner without distorting the memory estimate. The model estimates a useful schedule; it cannot know the exact moment an individual topic will be forgotten.

Data lives in the on-device Room database. Android cloud backup carries settings only. Android's phone-to-phone transfer also carries the study history when the OLD phone runs Android 9 or newer; from Android 8 it carries settings only. A transfer can be partial, so make a full backup (Settings → Export full backup) first, and compare the number of topics on the new phone before clearing the old one. Settings offers full backups to a folder you choose and optional research exports. A synced folder can move files off the phone. Research files contain sensitive pseudonymous metadata. Inspect the file and confirm the recipient before sharing. Keep patient identifiers out of all fields.

Languages: English, فارسی (right-to-left, Persian digits, Jalali calendar), Deutsch.

- **[Data integrity](docs/INTEGRITY.md)** — history ordering, model ownership, backup limits and regression checks.
- **[Research checks and validation plan](docs/SENSITIVITY.md)** — synthetic comparisons and the evidence still needed.
- **[Engineering notes](CLAUDE.md)** — historical decisions. For current behavior consult the implementation and [research brief](docs/RESEARCHER_PROMPT.md). Earlier twin comparisons described as “equal time” match modeled effort, or review counts in policy sweeps. No participant hours were measured.
- **[Export and repository privacy](docs/REPOSITORY_PRIVACY.md)** — handling of private data and historical copies.
- **[DESIGN.md](DESIGN.md)** — the original product and technical design write-up (partly historical).
- **[PUBLISHING.md](PUBLISHING.md)** — how to sign and ship a release.

## Run locally

**Prerequisites:** [Android Studio](https://developer.android.com/studio)

1. Open Android Studio → **Open** → choose this project directory.
2. Let Gradle sync finish (it downloads dependencies on first run; this can take a few minutes once).
3. Run the app on an emulator or device with the green ▶ **app** button.

No API keys or signing setup required — it builds and runs out of the box using Android's default debug signing.

## Tests and checks

JVM unit tests cover the scheduler math, the py-fsrs golden vectors, replay == live, database migrations, backup round-trip, and Persian/German date and text handling:

```
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
```

From a plain terminal on Windows, point `JAVA_HOME` at Android Studio's bundled JDK first (see [CLAUDE.md](CLAUDE.md)).

The research toolkit has its own checks (standard-library Python):

```
python3 tools/pilot/test_yadora_model.py && python3 tools/pilot/test_analyze.py
```

## Pilot and research

[`docs/RESEARCH.md`](docs/RESEARCH.md) collects the evidence behind the scheduler and the results of the
identical-twins simulation (`tools/pilot/simulate.py`). [`docs/PILOT.md`](docs/PILOT.md) is the protocol
for a two-month pilot with pre-registered decision rules; participants get
[`docs/PILOT_GUIDE_FA.md`](docs/PILOT_GUIDE_FA.md). Participants send Settings → *Share research data*
(no titles or notes), and `python3 tools/pilot/analyze.py exports/ --out pilot_report` turns the files
into a report.

Every push and pull request to `main` runs the same gate on GitHub Actions ([`.github/workflows/android-ci.yml`](.github/workflows/android-ci.yml)): unit tests, lint, and debug + R8-minified release builds.
