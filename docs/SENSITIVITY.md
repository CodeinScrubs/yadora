# What the synthetic checks tell us

12 December 2026 · FSRS-6 · YADORA-9 · research export 17

The results below are generated. No learner records enter this script. Run
`python3 tools/pilot/sensitivity.py` from the repository root with Python 3.12. The seed is 20261212.
The script prints the tables in this document and checks the no-repeat controls. No production thresholds,
model weights or memory updates are changed by these experiments.

## Same-day repeats

Both worlds use the same grade and date on initial study. The first holds latent memory fixed on a second
look that day. The second updates latent stability and difficulty using the FSRS-6 short-term rule.
The production scheduler always applies the recorded policy, independently of the simulated learner.

Each arm uses 4,000 generated topics. The first exposure is on day 0, followed by probes on days 1, 5, 18
and 50. Every probe has an independent chance of one immediate successful repeat. Both arms consume the same
uniform variates and rating draws even when no repeat occurs. Outcomes can diverge. The endpoint is the mean
latent recall probability on day 90. This isolates a fixed schedule and cannot estimate the efficacy of changing
a schedule. Small differences in this design give no reason to change the app.

| Chance of same-day repeat | Hold state | FSRS-6 update | Paired change, points |
|---:|---:|---:|---:|
| 0% | 89.723% | 89.723% | +0.000 |
| 10% | 89.723% | 89.748% | +0.025 |
| 50% | 89.723% | 89.823% | +0.100 |

The default Python world in `simulate.py`, `one_exam.py` and `residency.py` enables updates.
The ordinary controls avoid within-day repeats and must give identical results with the switch off.
The Android two-year fixture uses FSRS-6 and also excludes repeated selections in its random comparison.
The irregular year fixture keeps its original no-update latent learner and now evaluates a second latent
state on every original date and grade. Run `./gradlew :app:testDebugUnitTest --tests '*OwnerYearSoakTest'`
and look for “paired same-day sensitivity” in the test XML. In the paired run with the original grades held
fixed the final mean changed from 97.13976% to 97.13935%, approximately −0.00041 percentage points.
It cannot tell us how a person would have responded under another schedule.

## Whole-topic predictions against independent probes

Sixty simulated learners each have 48 topics split evenly between two synthetic subjects and two scopes.
At day 14, independent Bernoulli probes are drawn using each component's latent recall probability. Subject
multipliers are 0.75 and 1.25. Study speed varies by learner. Log-scale component variation is 0.2 for
three components and 0.95 for eight. Missing probes are more common for broad topics (18% versus 8%).
The artificial whole-topic judgement is positive for at least half correct, with a 10% chance of a
positive judgement below that threshold. Its gap from the fraction correct is descriptive only.

The single-state forecast uses topic stability. A second forecast knows the subject multiplier.
A third knows the true component probabilities and predicts their mean. This last assumption deliberately
favours the mixture and gives a benchmark for potential headroom. No model is fitted to test outcomes.
Probability range is the mean within-topic maximum minus minimum. Gains subtract alternative log loss
from single-state log loss in natural units per probe. Positive values favour the alternative. The 95%
percentile intervals resample learners, then whole topics within each learner, 1,000 times per stratum.

Missing topic probes 380/2880.

| Subject | Components | Topics | Accuracy | Report gap | Probability range | Single loss | Subject gain | Mixture gain, 95% CI |
|---|---:|---:|---:|---:|---:|---:|---:|---|
| A | 3 | 659 | 0.8214 | 0.0921 | 0.0291 | 0.4684 | 0.0032 | 0.0083 [0.0018, 0.0157] |
| A | 8 | 587 | 0.8239 | 0.1625 | 0.2145 | 0.4636 | 0.0029 | 0.0107 [0.0044, 0.0183] |
| B | 3 | 676 | 0.8580 | 0.0858 | 0.0261 | 0.3983 | -0.0002 | 0.0027 [-0.0032, 0.0081] |
| B | 8 | 578 | 0.8536 | 0.1429 | 0.1915 | 0.4133 | -0.0012 | 0.0048 [0.0010, 0.0084] |

Scope and heterogeneity move together here. Their separate effects cannot be identified. A larger report gap
in broad topics could reflect the definition of success. Some strata include zero gain even with an oracle.

### Proposed prospective protocol

Before collecting anything, obtain study approval where applicable, consent, a named custodian, an access list
and a deletion date. Register the following design and the analysis code before unblinding any outcomes.

1. Sample eligible topics within learner, subject, scope and method. Begin with a feasibility phase of up to
   four randomly selected topics per learner per week. Record eligible, sampled, declined and missed probes,
   duration and withdrawal. Choose the final cohort size from blinded clustering and completion estimates.
2. Define three to eight independently scorable concepts per topic before sampling. Freeze two equivalent
   prompt sets, the marking rubric and the time window. Avoid patient information. Record the forecast and
   overall unaided judgement before showing prompts, scores or explanations. Use a held-out prompt set,
   blind scoring to the forecast and double-score a random tenth for agreement.
3. Primary endpoint is held-out log loss per concept, averaged within topic, then learner. Also report Brier
   score, calibration and the dispersion of component outcomes. Record the actual delay. Separate prior
   exposure, intervening study and method. Compare the frozen app forecast, a subject/scope adjustment
   and a regularized component mixture using only previously observed outcomes. Split by time and reserve
   a separate set of learners for external validation. No held-out data may tune the mixture.
4. Resample learners then topics, preserving all repeated observations together. Report paired 95% intervals
   overall and by prespecified stratum. Show missingness by predicted recall and workload, complete-case
   results and bounds setting all missing answers to failed or recalled. Report burden, agreement and
   completion before accuracy. If completion falls below 80% or median burden exceeds five minutes per
   sampled topic, revisit feasibility before expanding.
5. Proposed review threshold is a lower 95% bound above 0.005 nats improvement per concept on new learners,
   with no material calibration deterioration in any prespecified stratum. This is a proposed decision rule
   for review, not an automatic launch. There is no claim that this study is registered or running.

## Repeated opportunities to adopt a personal model

This is a stress test of the statistical part of the gate. Each row uses 1,000 synthetic learners per
condition. A learner has four subjects and a persistent topic effect. Forgetting varies over 12 looks.
Optimistic rating noise varies from 0 to 17% of misses. Missingness is 8% for reported successes and 20%
for reported misses. The first look uses 640 eligible reviews. Later looks occur after 20% additional
evidence or 30 days at seven retained reviews per day, whichever comes first.

The most recent four fifths by save order approximate forward validation coverage. Losses are computed
on the same answers for both forecasts. Under the null the two predictions are symmetric perturbations
around a common forecast, with a fair sign fixed per topic. They are equally good **in expectation across
learners**. Chance imbalances can persist within one learner. Under signal the candidate also captures
20% of the deviation between the common forecast and latent recall. Neither arm runs the optimizer.
The real fit, grade-order, weight-bound and interval-length guards can change actual adoption rates.

“Ever passed” counts learners crossing at least once, with a Wilson 95% interval over learners.
The first row uses the app's one-sided paired z threshold 2.33. The second uses the same threshold with
topic-clustered standard errors. The third divides a 1% one-sided budget across 12 looks with a normal
critical value. This is a finite-horizon comparison and gives no guarantee for unlimited refits.

| Topics | Decision statistic | Null ever passed, 95% CI | Signal ever passed, 95% CI | Missed signal |
|---:|---|---|---|---|
| 80 | Review z | 16.1% [14.0, 18.5] | 96.3% [94.9, 97.3] | 3.7% |
| 80 | Topic z | 4.1% [3.0, 5.5] | 77.0% [74.3, 79.5] | 23.0% |
| 80 | Topic z, 12-look spending | 0.4% [0.2, 1.0] | 38.0% [35.0, 41.0] | 62.0% |
| 320 | Review z | 7.8% [6.3, 9.6] | 99.2% [98.4, 99.6] | 0.8% |
| 320 | Topic z | 3.6% [2.6, 4.9] | 98.4% [97.4, 99.0] | 1.6% |
| 320 | Topic z, 12-look spending | 0.2% [0.1, 0.7] | 89.6% [87.6, 91.3] | 10.4% |

The plain statistic crosses often in the null worlds. Accounting for topic clustering reduces crossings.
The most conservative rule also misses many planted signals for 80 topics. Keep the current production
threshold and all existing safeguards pending prospective testing. Do not interpret any row as the
percentage of real app users receiving an incorrect model.

For validation, run the actual optimizer offline on consented chronological prefixes, including rejected
fits. Freeze each candidate before the next block. Record the reason for every acceptance or refusal,
compare predictions prospectively and keep a separate later block for durability. Compare policies on
identical learners and look times. Include a paired label-swap control at the topic level and simulated
null histories with known parameters. Report cumulative crossings, confirmed gains, false selections,
missed gains and delay by evidence size. Separate resampling by learner and topic, assess missing ratings
and audit dropout. Pre-register the horizon, error budget and minimum gain before reviewing results.
