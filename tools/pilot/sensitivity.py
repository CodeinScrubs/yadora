"""Reproduce the synthetic tables in docs/SENSITIVITY.md with Python 3.12.

No files are read. This is a stress test of assumptions, not a fitting or deployment path.
Run from the checkout with python3 tools/pilot/sensitivity.py.
"""
from collections import defaultdict
from dataclasses import replace
import math
import random
from statistics import NormalDist, fmean, quantiles

import one_exam
import residency
import simulate as sim
import yadora_model as ym

SEED = 20261212
LOOKS = 12
REPLICATES = 1000


def loss(p, answer):
    return -math.log(p if answer else 1 - p)


def wilson(hits, n):
    """95% interval over independent simulated learners, not over individual looks."""
    z = 1.959963984540054
    p = hits / n
    d = 1 + z * z / n
    mid = (p + z * z / (2 * n)) / d
    half = z * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / d
    return f"{100*p:.1f}% [{100*(mid-half):.1f}, {100*(mid+half):.1f}]"


def z_scores(rows):
    """Review-level paired z and intercept-only sandwich SE clustered by topic with G/(G-1)."""
    n = len(rows)
    mean = fmean(x for _, x in rows)
    by_topic = defaultdict(float)
    squares = 0.0
    for key, x in rows:
        by_topic[key] += x - mean
        squares += (x - mean) ** 2
    g = len(by_topic)
    if g < 2:
        return 0., 0.

    def z(variance):
        return mean / math.sqrt(variance) if variance else (math.inf if mean > 0 else 0.)

    return z(squares / (n * (n - 1))), z(sum(s*s for s in by_topic.values()) * g / ((g - 1) * n*n))


def gate(seed, topics, signal):
    """Paired losses from synthetic forecasts. Null forecast labels are exchangeable within topic."""
    rng = random.Random(seed)
    # The same learner, topic mix, answer/missingness draws and candidate perturbations in both arms.
    effects = [(rng.gauss(0, 0.85), rng.choice((-1, 1))) for _ in range(topics)]
    bias = rng.uniform(0, 0.17)
    rows = []
    passed = [False, False, False]
    spent = NormalDist().inv_cdf(1 - 0.01 / LOOKS)
    target = 640
    for look in range(LOOKS):
        # Seven retained observations per day. Refit at 20% evidence growth or after 30 days.
        # The per-look pool uses the last four fifths by saved order as a fold-coverage proxy.
        if look:
            target = min(math.ceil(target * 1.2), target + 30 * 7)
        while len(rows) < target:
            topic = rng.randrange(topics)
            effect, sign = effects[topic]
            subject = (topic % 4 - 1.5) * .24
            baseline = 1.3 + subject - .06 * look
            true_p = 1 / (1 + math.exp(-baseline - effect))
            reported = rng.random() < true_p + bias * (1 - true_p)
            if rng.random() < (0.08 if reported else 0.20):
                continue
            center = 1 / (1 + math.exp(-baseline))
            # Random sign by topic makes the models equally good in expectation under the null.
            # Under signal the candidate also captures part of the persistent topic deviation.
            current = center - sign * .035
            candidate = center + sign * .035 + signal * (true_p - center)
            rows.append((topic, loss(current, reported) - loss(candidate, reported)))
        held = rows[len(rows)//5:]
        plain, cluster = z_scores(held)
        for j, hit in enumerate((plain >= 2.33, cluster >= 2.33, cluster >= spent)):
            passed[j] |= hit
    return passed


def gates():
    print("| Topics | Decision statistic | Null ever passed, 95% CI | Signal ever passed, 95% CI | Missed signal |")
    print("|---:|---|---|---|---|")
    for n in (80, 320):
        hits = []
        for signal in (0., .20):
            results = [gate(SEED + i, n, signal) for i in range(REPLICATES)]
            hits.append([sum(x) for x in zip(*results)])
        for j, label in enumerate(("Review z", "Topic z", "Topic z, 12-look spending")):
            null, alt = hits[0][j], hits[1][j]
            print(f"| {n} | {label} | {wilson(null, REPLICATES)} | {wilson(alt, REPLICATES)} "
                  f"| {100*(1-alt/REPLICATES):.1f}% |")


def components():
    """A fixed-horizon, independent test of held-out components with nested resampling."""
    rng = random.Random(SEED)
    model = ym.Fsrs6()
    strata = defaultdict(lambda: defaultdict(list))
    missing = total = 0
    for learner in range(60):
        speed = math.exp(rng.gauss(0, .28))
        for idx in range(48):
            subject = "B" if idx % 2 else "A"
            wide = idx % 4 >= 2
            n = 8 if wide else 3
            # The baseline has one stability. A proxy knows the subject multiplier.
            # An optimistic mixture knows the true component stabilities.
            stability = math.exp(rng.uniform(math.log(3), math.log(20)))
            adjusted = stability * (.75 if subject == "A" else 1.25)
            probs = [model.retrievability(14, adjusted * speed * math.exp(rng.gauss(0, .95 if wide else .2)))
                     for _ in range(n)]
            answers = [rng.random() < p for p in probs]
            total += 1
            if rng.random() < (.18 if wide else .08):
                missing += 1
                continue
            actual = fmean(answers)
            # Self-report is a single thresholded judgement, not a test of every component.
            reported = float(actual >= .5 or rng.random() < .1)
            predictions = (model.retrievability(14, stability), model.retrievability(14, adjusted), fmean(probs))
            losses = [fmean(loss(p, a) for a in answers) for p in predictions]
            row = (actual, reported - actual, max(probs) - min(probs), losses[0],
                   losses[0] - losses[1], losses[0] - losses[2])
            strata[subject, n][learner].append(row)

    print(f"Missing topic probes {missing}/{total}.\n")
    print("| Subject | Components | Topics | Accuracy | Report gap | Probability range | Single loss | "
          "Subject gain | Mixture gain, 95% CI |")
    print("|---|---:|---:|---:|---:|---:|---:|---:|---|")
    for (subject, width), groups in sorted(strata.items()):
        rows = [x for group in groups.values() for x in group]
        values = [fmean(col) for col in zip(*rows)]
        # Give topics equal weight within stratum. Each draw resamples learners first and whole topics second.
        clusters = list(groups.values())
        draws = []
        for _ in range(1000):
            sample = rng.choices(clusters, k=len(clusters))
            draws.append(fmean(row[-1] for group in sample for row in rng.choices(group, k=len(group))))
        q = quantiles(draws, n=40, method="inclusive")
        print(f"| {subject} | {width} | {len(rows)} | " + " | ".join(f"{x:.4f}" for x in values)
              + f" [{q[0]:.4f}, {q[-1]:.4f}] |")


def repeats():
    """Pair latent worlds, with no production policy changes and no RNG consumed by the alternate world."""
    sc = sim.Scenario("control", days=40)
    cfg = one_exam.Cfg(n_topics=90, budget=18, days=40)
    alt = replace(sc, same_day_updates=False)
    assert sim.run_pair(sc, SEED) == sim.run_pair(alt, SEED)
    assert one_exam.run(cfg, SEED) == one_exam.run(replace(cfg, same_day_updates=False), SEED)
    classes = sim.make_classes(sc, SEED)
    _, cost = sim.run_yadora(sc, classes, SEED)
    assert residency.run_ladder(sc, classes, SEED, cost) == residency.run_ladder(alt, classes, SEED, cost)
    assert residency.run_plain_fsrs(sc, classes, SEED, .90) == residency.run_plain_fsrs(alt, classes, SEED, .90)
    print("| Chance of same-day repeat | Hold state | FSRS-6 update | Paired change, points |")
    print("|---:|---:|---:|---:|")
    for rate in (0., .10, .50):
        means = []
        for update in (False, True):
            mem = sim.TrueMemory(ym.DEFAULT_WEIGHTS, 1., update)
            rng = random.Random(SEED)
            scores = []
            for i in range(4000):
                topic = sim.Topic(i, 0, 0., 0., 0)
                mem.seed(topic, sim.pick(rng, sim.FIRST_GRADES))
                for day in (1, 5, 18, 50):
                    draw, grade = rng.random(), sim.pick(rng, sim.SUCCESS_GRADES)
                    mem.update(topic, day, grade if draw < mem.r(topic, day) else ym.AGAIN)
                    repeat, rating = rng.random(), sim.pick(rng, sim.SUCCESS_GRADES)
                    if repeat < rate:
                        mem.update(topic, day, rating)
                scores.append(mem.r(topic, 90))
            means.append(fmean(scores))
        print(f"| {rate:.0%} | {means[0]:.3%} | {means[1]:.3%} | {100*(means[1]-means[0]):+.3f} |")


if __name__ == "__main__":
    repeats()
    print()
    components()
    print()
    gates()
