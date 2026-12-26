# The two-month pilot: protocol, data and decision rules

For the organiser, and for whoever — a person or an AI — analyses the data afterwards. Participants get
the short Persian guide in [PILOT_GUIDE_FA.md](PILOT_GUIDE_FA.md). The reasoning behind the design is in
[RESEARCH.md](RESEARCH.md).

## What two months can and cannot answer

**Can:**

- whether every phone scheduled exactly what the rules say (the integrity replay);
- whether friends use it as intended: first ratings on the study day, reviews near their dates, the backlog;
- whether each phone delivered a reminder every day, on time (Doze and the makers' battery managers over real
  weeks, which no afternoon of device testing shows);
- whether reported recall matches predicted recall, overall and at the first review;
- whether memory ratings follow question scores;
- whether learners forget faster or slower than the defaults assume;
- whether a pooled refit predicts better;
- which review methods hold up.

**Cannot:** anything about intervals longer than ~2 months, and the twin claim itself (there is no control
twin). Rerunning `tools/pilot/simulate.py` on weights fitted to the pilot's own learners makes the simulated
memory more like theirs, which makes the simulated twin result more credible; it is still a simulation, in
which both twins' memories are a model, and it observes no real control. A randomised control arm inside the
app was rejected on purpose: withholding reviews from a friend's topics is exactly the downside the standard
forbids. A study comparing Yadora with another accepted way of reviewing (both groups review) would be a
separate decision.

## Setup (week 0)

1. **Distribute one signed build through Google Play's internal or closed testing track.** Build it from a
   tagged commit with a higher `versionCode`. Every participant runs the same build, and the build is
   written down (it is also in every export). Do not hand out a debug APK, or an APK signed with any other
   key. Android refuses to update an app in place when the signing certificate changes, so moving to the
   Play version later would mean uninstalling, and uninstalling deletes the pilot data. If a sideloaded
   build is unavoidable, participants must export a full backup (Settings → Export full backup) before
   switching, then restore it.
2. On each phone:
   - finish onboarding, including the REMINDERS step: grant notifications and exact alarms;
   - on Samsung, Xiaomi, Huawei, Oppo and Vivo, set Yadora's battery use to unrestricted;
   - send yourself a test reminder (Settings → Send a test reminder);
   - turn on automatic backup (Settings → Data) into a folder, ideally one a cloud app syncs. Two months of
     pilot data must survive a lost or reset phone.
3. **Keep the defaults**: retention target 0.90 and the default daily limit, unless the participant has a
   reason. Nobody changes them mid-pilot; a change mid-way splits the data in two.
4. Note each participant's research ID (Settings, next to "Share research data") against their name,
   in a separate, access-restricted key. The export is pseudonymous and may itself identify a learner.
5. Before collection, give each participant the named recipient, approved channel, purpose, authorised readers,
   retention deadline and a withdrawal/deletion contact. Record consent separately. Do not collect files until these
   details are confirmed. Sharing is voluntary. Explain any limits on deletion after aggregation. Delete raw exports
   and the linkage key on the agreed schedule. Never include patient identifiers in any field, including titles,
   notes and sources. Do not send full backups.

## What participants do

Everything is in the Persian guide. The essentials:

- **One topic = the scope the learner names**, whether broad (asthma) or narrow (asthma treatment).
  Record a review after covering that whole scope. A scope line is optional; topics need not have equal
  size or take one sitting. Larger scopes make a single memory rating harder to interpret.
- **Rate the first study the same day**, ideally straight after studying ("Save and rate now"). The
  schedule counts from that moment; a study logged a day late can say "Studied: yesterday".
- **Choose a topic and review it outside the app**, by any method, then record memory and understanding.
  The memory rating is the learner's overall judgement after the review (what was still there, how well
  they know it now, how heavy the topic is) with ONE fixed point (the owner's definition, 2026-10-09):
  **Forgot = most of it was gone when they came back to the topic, even if they know it well after
  reading.** No separate pre-study estimate or quiz is required; these grades are a self-rating, not an
  objective recall test. The understanding question follows every answer, Forgot included.
- **"Forgot" is not failure.** It is the most useful answer the model gets: the schedule learns from Forgot
  or not. Rating a lost topic "Hard" can mislead the schedule (RESEARCH.md §2.2). Hard for a heavy,
  memorization-dense topic that was still there is fine: it brings the topic back sooner.
- Optionally tick how you reviewed, and if you did questions, the score; and, under the understanding
  question, about how long the review took (10, 20, 30, 45 or 60+ minutes; none = not known). Ten
  seconds; it is what lets the pilot tell methods apart, check the ratings and see whether the workload fits.
- **Logged a review late?** The "Reviewed: today" chip on the rating screen says yesterday or an earlier
  day, and a review's day can be corrected from the topic's history.
- "Not today" and missed days are fine. Deleting and re-adding a topic is not: it throws away its history.
  Edit it instead.

## Collecting data

At **week 2** (a sanity check that catches phone-specific bugs early) and at **week 8**:
If consenting, use Settings → **Save research data to a file** and inspect the JSON locally. Send only the
reviewed copy through the agreed channel to the named organiser. **Share research data** creates a new export
and opens the Android chooser. The developer receives nothing automatically. Delete saved and synced copies
separately. For a copy already sent, request deletion from the organiser using the research ID.

The file (`yadora_research_YD-XXXX-XXXX_<date>.json`):

- **Contains:** every review's timing, ratings, predictions and intervals, methods, scores, settings,
  model parameters, optional minutes and the 60+ flag (v17), subject and collection names, app version, device model and
  Android version; time zone; where the last crash happened (error types and code lines, without the messages, which can quote
  what was typed; v18); the research ID; every reminder alarm (when it was due, how
  late it came, whether the phone was in Doze) and what the phone allowed reminders to do when the file was made
  (notifications, exact alarms, battery optimization, standby bucket); each tap on a reminder, the alarm or the widget
  that opened the app; and every corrected rating with the answer it replaced.
- **Does not contain:** topic titles, notes, scope lines, key points or sources.

It is sensitive, not anonymous: subject names and a device model can identify someone who knows them.
Keep the files private and do not publish them. Report estimate coverage and the 60+ fraction before medians.
For each participant, compare missingness by subject, method and study stage. Show lower bounds separately for
reviews and first studies. The screen-open interval cannot fill missing study estimates.

A full backup (Settings → Export full backup) is a different file: it contains titles and notes. The
analysis refuses it.

## Analysis

```
python3 tools/pilot/analyze.py path/to/exports/ --out pilot_report
python3 tools/pilot/simulate.py --weights pilot_report/fitted_weights.json   # only if the fit ran
```

Standard library only. `pilot_report/` gets:

- `report.md`: the findings, including the standard calibration checks for each weight set: the Brier score,
  observed over expected, calibration-in-the-large and the calibration slope, with 95% intervals (descriptive;
  the decision rules below do not read them); per phone, how many posted reminders were tapped within three hours
  and followed by a review that day; and whether the first rating predicts the first real review better than
  ignoring it (a rating given right after studying measures fluency more than memory). Since 2026-10-03 also:
  - the calibration gap with a 95% interval that counts each topic's reviews as one cluster, and its design
    effect (how far the review count overstates the evidence);
  - calibration by subject;
  - each learner's raw interval scale with its 95% interval;
  - the spread between learners that the app's prior assumes, which turns the 120 pseudo-reviews into a measurement
    once enough learners exist;
  - memory ratings against bands of the question score, the only objective view of generous rating;
  - per phone, the daily load (export v15: one DAILY_SNAPSHOT a day with what was due, how much was overdue and for
    how long, and what the daily limit held back), the backlog's trend per 30 days, drawn through the snapshots taken
    before any review that day when there are 14 of them (one taken after the day's reviews counts fewer overdue, and
    mixing the two made a steady backlog look like a growing one in an outside audit's test), the first day each build
    ran there (APP_VERSION), the phone's time zones (TIME_ZONE) and every change of the daily limit, the retention
    target or the reminder time (SETTINGS_CHANGED). Descriptive; no rule reads them. A backlog that grows for months
    is the first thing to ask the learner about before reading their calibration;
- `summary.json`: the same numbers, machine-readable;
- `reviews.csv`, `topics.csv`, `participants.csv`: tidy tables, UTF-8, open in Excel.

The toolkit checks itself: `python3 tools/pilot/test_yadora_model.py` and `python3 tools/pilot/test_analyze.py`.

## Decision rules (fixed before the data exists)

Amended on 2026-12-27, before any pilot data, after an outside audit fed the toolkit files that made a rule say OK or
LOOK for the wrong reason (D1, D2, D4, D5, D8, D9, D10, D11; what changed is under the table). No threshold moved.

Each rule gets one verdict:

- **OK**: no change indicated.
- **LOOK**: simulate a candidate change with `simulate.py` before arguing for it.
- **BUG**: fix first and read nothing else.
- **WAIT**: too little data.

No rule authorises a change on its own: a LOOK is a reason to investigate, and anything listed as a
settled decision in CLAUDE.md stays settled unless the owner reopens it.

| id | question | threshold | if LOOK |
|---|---|---|---|
| D1 | Did every phone schedule exactly what the rules say? | 0 replay mismatches, 0 self-check issues, and a whole file | BUG. Find the phone, the build and the log in `report.md` §2. A time-zone change is the one benign cause. |
| D2 | Does reported recall match the calibrated prediction? | within 5 points, n ≥ 300 and ≥ 20 effective topic clusters; without a clustered interval WAIT, even for a small point gap; past 5 points it is LOOK only if the topic-clustered 95% interval of the gap excludes 0, otherwise WAIT (amended 2026-10-03). Judged for the published defaults pooled and for each learner's personal set on its own: a set's id is local to one phone (2026-10-03) | The per-user calibration is not keeping up. Check D4 before touching it. |
| D3 | First review after a Hard / Medium / Easy first rating: close to predicted? | n ≥ 60 per rating; LOOK when more than 7 points below, or more than 5 points above AND over 95% recalled | Compare "implied S0" with the default. Simulate a first-study prior for topics, or a different cap, before changing either. |
| D4 | Do most learners forget systematically faster or slower than the defaults? | most raw scales inside 0.8–1.25, among ≥ 3 participants with ≥ 100 evidence reviews each; LOOK only if most of them are outside on the same side with an interval that leaves out 1, otherwise WAIT | A population prior for the calibration, or a Yadora default weight set (see D5). |
| D5 | Does the pooled refit beat the defaults on held-out reviews? | one-sided paired z ≥ 2.33 (the app's own bar), with the first-rating grades in order and intervals no longer than the defaults' (the app's two other conditions, added 2026-10-03) | A candidate Yadora default set. It ships only under a new parameter-set id, after the goldens and replay tests, and never overwrites FSRS-6's published defaults. |
| D6 | Do memory ratings follow question scores? | rank correlation ≥ 0.3, n ≥ 50 | Ratings are noisy or inflated. Change the rating copy first (the cheapest fix). Consider suggesting a rating from the score, never overriding it. |
| D7 | After a Questions review, does the next one go better than after a Reading one? | difference < 5 points within learners, n ≥ 100 each; a topic-clustered interval is required (≥ 20 effective topic clusters overall, ≥ 2 effective topics per learner/method). At 5+ points it is LOOK only if the interval excludes 0; with no interval it is WAIT. | Investigate source, timing, topic and rating differences. This is an observational association. A method-specific gain needs a separate prospective validation; refitting these same observations cannot establish causality. |
| D8 | Are fewer than 25% of reviews more than 3 days late? | < 25% of the reviews with a known date plus the topics still waiting at export, n ≥ 100 | Adherence or reminder problem, not a model problem. Check the reminder events per phone. |
| D9 | Are at least 80% of first ratings given on the study day? | ≥ 80%, n ≥ 50 | The first-rating flow is being skipped. Look at "Save and rate now" and the Today prompt. |
| D10 | Are fewer than 40% of successful reviews answered Partial/Confused? | < 40% of the successful reviews that carry an answer, n ≥ 100 | The repair clock is adding a lot of load. Check its backoff in simulation. |
| D11 | Did every phone deliver a reminder on at least 95% of days, and at least 95% within 10 minutes of their time? | per phone with ≥ 14 days of reminder data (export v13+); a day on which Android refused every reminder counts as missed; WAIT when no alarm says how late it came | A phone that drops or delays reminders. Read its "health at export" in `report.md` §3 first (battery optimization, exact alarms, standby bucket) and fix that phone's settings. If they were right, it is a bug in the reminder path: a missed reminder is a product failure. |

What the 2026-12-27 amendments changed, each with a test in `tools/pilot/test_analyze.py`:

- **D1** also asks whether the file is whole. The replay judges only the logs it is given, so a file that had lost most
  of its logs, held an id twice or named a scheduler nobody wrote still read "0 mismatches, OK". What was not compared
  (merged topics, logs of an older model) is now named beside the verdict.
- **D2** and the calibration tables leave out a second look on the same day. FSRS-6 predicts it at 100% by construction
  and it is answered minutes later, so it says nothing about delayed recall.
- **D4** needs evidence per learner. Three learners with one review each used to give three raw scales of 4.00 and a LOOK.
- **D5**'s time split counts only the reviews the fit scores, and the report lists the held-out reviews per participant.
- **D8** reads the date the app stored with the review (export v15+) instead of rebuilding it, leaves out reviews of
  unknown timing, and counts topics still waiting more than 3 days after their date. Before, the share improved when a
  learner stopped coming back to the hard topics.
- **D9** counts a first rating as given on the study day only if it was SAVED that day (`loggedAt`, v16+). One saved later
  and dated back is reported on its own.
- **D10** divides by the successful reviews that carry an answer. With no answers at all it read "0%, OK".
- **D11** counts a day whose reminders Android refused to post (the outcome `not_posted`) as missed. An unknown lateness
  used to read as on time.

Why these thresholds:

- D2 and D3 allow ~5–7 points, because two months of self-reported recall on whole topics cannot resolve
  finer than that.
- D3's upper side (the rule since 2026-09-24; the table gave only "−7 to +5" until an outside audit, 2026-10-04, found
  an OK at +8.3 points): recall above the prediction at the first review is not a problem in itself, since the 5-day
  first-study cap brings that review early on purpose. It is LOOK only when the first review was also nearly certain
  (over 95% recalled), so early that it was close to wasted. Below the prediction, 7 points is enough.
- D11 (added 2026-10-03, before any data): every reminder alarm that reaches the app is logged, and every day
  with reminders on has at least one (the set time or the second slot fires even when nothing is due), so a day
  without one is a reminder the phone never delivered. Days with reminders switched off in Settings are left
  out. Exact alarms come within seconds, even in Doze; 10 minutes leaves room for a busy phone, and an inexact
  alarm (no exact-alarm permission) can come up to about an hour late, which D11 should flag.
- D5 applies the app's bar and its two safety conditions (grades in order, never longer than the defaults), so
  the pilot cannot propose weights the app would refuse for those reasons. The procedure differs: the pilot refits
  five weights (w1–w3, w8, w20) on everyone's reviews with one time split at 75%; the app fits all 21 for one learner
  and judges them over four forward folds. Until 2026-10-03 the pooled fit was judged on z alone, and an outside audit
  got a "better" set with S0(Hard) at 12.5 days over S0(Good) at 0.14. Two limits, stated before the data exists
  (2026-09-28): the split is in TIME within the
  same participants, so a pass shows the refit predicts these learners' later reviews, not a new student's;
  and reviews of one topic or one person are not independent, so z ≥ 2.33 is a nominal 1% bar, not a real
  one. A LOOK on D5 is therefore not enough for a default that new users get: first hold out whole
  participants (fit on all but one, score the one left out, for each) and require the gain there too.
- D6's 0.3 is a modest bar: questions and "how much of the topic" measure overlapping but different things.
  If D6 leads to a score-based suggestion, two details matter. It stays a suggestion and never overrides the
  rating (settled). And a multiple-choice score has a chance floor: k right of n on c-option questions reads as
  recall (k/n − 1/c) / (1 − 1/c), floored at 0. D6's rank correlation hardly moves under that correction
  (it is monotone; only the floor adds ties). A suggestion rule would change.
- If D7 shows a difference, the candidate change is a multiplier on the stability GAIN, not on stability:
  S′ = S · [1 + m · (SInc − 1)], where SInc is FSRS-6's own growth factor. Reading is anchored at m = 1. The
  multiplier is fitted with the 21 weights frozen, on successful recalls only, so it cannot trade variance
  with them. D7's comparison is observational: learners choose their method, and harder topics may draw
  more questions. The difference is therefore taken WITHIN each learner who used both methods at least 10
  times (each their own control; amended 2026-09-28, before any data): pooled, a generous rater who mostly
  does questions and a strict one who mostly reads would look like a method effect. It stays observational
  (topics are still chosen by the learner). Stronger designs exist: weighting by the chance of choosing each
  method, or the app suggesting a method at random for a few topics. The random suggestion steers how
  participants study, so it is the owner's decision for a later study, not part of this pilot.
  A fitted m is a candidate to simulate, not a measured effect. (Outside reviews, 2026-09-28:
  one plan multiplied stability itself, up to ×1.25; a follow-up answer used this gain form with m up to 2.2.
  Neither range has a source.)

### What each rule can detect (computed 2026-10-03, before any data)

Outside researchers asked what these rules can and cannot find with a handful of learners. The answers were
computed with normal approximations, and the D4 row with the measured noise of the raw scale
(`tools/pilot/test_analyze.py` checks that noise against simulation). Read a WAIT or an OK with them in mind: with
few learners, silence is not proof that nothing is wrong.

| rule | the evidence it gets | false alarm (nothing wrong) | what it catches |
|---|---|---|---|
| D2 | 300 reviews; the design effect of the gap was 2.1 on the fixture's simulated learner | under 1% if the reviews were independent, about 4% at a design effect of 2 (before the 2026-10-03 interval requirement, which removes most of that) | an 8-point gap about 9 times in 10 |
| D3 | 60 first reviews per first rating: a standard error of 4–5 points | about 13% at 90% predicted | a 10-point shortfall 7 times in 10, a 15-point one 9 in 10 |
| D4 (the scale threshold alone, before the 2026-12-27 interval requirement, which lowers both columns) | per learner, 150–600 evidence reviews (an average learner's raw scale falls outside 0.8–1.25 about half the time at 150, a fifth at 600) | with 5 learners, 24% at 150 reviews each, 10% at 300, 2% at 600; with 10 learners, 5% / 1% / 0% | with 300+ evidence reviews each: a group whose scale is truly 0.75 (or 1.35) about 2 times in 3, 0.6 (or 1.7) nearly always |
| D6 | 50 scored reviews | a true rank correlation of 0.5 reads below 0.3 6% of the time | a true correlation of 0.1 is flagged 92% of the time, 0.2 76% |
| D7 | 100 independent next-review outcomes after each method, within learners | 24% on the old 5-point threshold alone; 5% with the interval requirement, **in the independent-review simulation only** | a true 10-point difference 65% of the time (92% at 200 each), in that simulation; repeated topics do not provide this independent sample size |

- **D4 at 8 weeks is a screen.** A LOOK sends a population prior to D5's held-out test anyway, so a false
  alarm costs a simulation, not a change.
- **The calibration slope** (descriptive, no rule) has a wide interval by design: the schedule puts almost every
  review near 90% predicted recall, where the slope has little leverage.
- **The generous-rating rate** cannot be estimated for one learner in 8 weeks. A learner who calls lapses Hard
  looks like a slow forgetter, and only the question score tells them apart. That needs about 80 scored lapses
  for ±10 points, about 600–800 scored reviews per learner. Pooled over the pilot it is within reach.
- **The two amendments do not move the thresholds.** They ask the threshold to be crossed by more than noise:
  D2 now uses the topic-clustered interval, and D7 the within-learner interval.

The D7 interval now also clusters on topic **inside each learner**, preserving covariance when a topic
appears under both methods. This is conditional uncertainty for the observed learners, not inference
about the population of students. The minimum of 20 effective topic clusters is a heuristic for the approximate normal
interval, not an 80%-power calculation. It uses the concentration of absolute cluster weights, combining
both methods when a topic is shared; signed score cancellation cannot create extra evidence. `test_method_uncertainty.py` simulates 1,000 null comparisons:
40 topics per method, 10 identical repeats per topic, both methods with the same 80% outcome probability.
Treating reviews as independent produces 508 false LOOK results; clustering on topic produces 48.
These are controlled synthetic checks of the uncertainty calculation, not evidence of a learning benefit.
The "next" event follows saved log ids; a first-study exposure or a legacy-model event is not skipped
to create an artificial pair, and a prediction recomputed after a correction is not eligible.

## Optional: a direct retention check at week 8

This is the closest the pilot can come to the twin quiz without a control group. It happens outside the app:

1. For each participant, draw 20 topics at random from those studied in weeks 1–4, using `topics.csv`
   (look the titles up on their phone).
2. For each topic, the participant writes how much they remember **now** (0–100%) and answers 5 questions
   from a question bank on it, without reviewing first.
3. Compare three things: the model's predicted recall today, their estimate, and the question score. The
   prediction is `stability_after` of the topic's last review, read on the curve of the model and weight set
   that scheduled it (the `scheduler` and `weight_set` columns; a personal set has its own curve), with the
   time since that review counted in whole local calendar days as the app counts it. Report it both raw and
   with the review's `calibration_scale` applied to the stability.

If predicted and measured recall agree, the memory model the twin simulation runs on is supported for these
learners. That is all it shows: the twin comparison itself stays a simulation, because the pilot has no
control group, and 20 topics with 5 questions each measure one person's recall only roughly. Record the
results next to the exports; the toolkit does not need them.

## Handing the data to an AI

Give it `report.md`, `summary.json`, `reviews.csv`, `topics.csv`, `CLAUDE.md`, `docs/RESEARCH.md` and this
file, with this prompt:

> You are analysing a two-month pilot of Yadora, an offline Android app that schedules WHEN medical
> students review a topic (FSRS-6 plus a product layer), not a flashcard app. Read CLAUDE.md first,
> especially "Settled decisions": do not propose anything listed there as rejected unless the data directly
> contradicts the reason given. Then:
>
> 1. Check report.md §2 (integrity). Any mismatch is a bug: say which phone, build and log, and what code
>    path could produce it.
> 2. Go through decision rules D1–D11 in docs/PILOT.md. For every LOOK, use reviews.csv to test whether it
>    holds per participant, or whether one person drives it.
> 3. For any change you recommend, state the expected effect and how to test it with
>    tools/pilot/simulate.py, and name the tests that must change (goldens, ReplayEqualsLiveTest,
>    SchedulerInvariantsTest).
> 4. Separate what the data shows, what it suggests, and what it cannot tell. Do not claim the algorithm
>    is validated. The implementation can be verified; the predictions can only be calibrated against
>    this data.

## Timeline

| when | what |
|---|---|
| week 0 | build tagged, installed, onboarding done, reminders tested, research IDs noted |
| week 2 | first export from everyone → `analyze.py` → fix any D1 bug, fix the settings of any phone the reminder table in §3 flags, reply to confusion |
| weeks 3–8 | normal use; no setting changes |
| week 8 | final export, optional retention check, full analysis, simulation on fitted weights |

Weight concentration matters as well as raw cluster count: 40 topics in each method can still mean only about
1.08 effective topics per arm if one topic contributes 1,000 reviews and the others one each. A fixed-seed
1,000-run null experiment produced 298 false LOOK results with the raw-count guard; the concentration guard
withholds all those intervals (zero LOOK). This is refusal of insufficient evidence, not demonstrated 95% coverage.
The Kish index (sum weights)^2 / sum weights^2 is a concentration diagnostic, not a power/sample-size estimate.
The same guard protects the calibration-gap interval; observed point estimates remain unchanged.
