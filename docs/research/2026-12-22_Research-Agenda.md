# Research agenda — 2026-12-22

**Status: in progress. P1 landed on 2026-12-22 and P2 passed on 2026-12-23. P3's first bot plays
level with `alphabeta` at best, so nothing here is stronger than what ships.**

Build a bot that is stronger than `alphabeta`, above all on large boards, by giving it an evaluation
learned from the whole board instead of from a fixed list of readings.

It opens on a human observation: the release owner finds every current bot easy to beat on a large
board such as 40x40. The proposed answer is a small convolutional network that suggests moves and
judges positions, with ordinary search handling close-range tactics.

The two cheapest questions come first, and either can stop the agenda: *is a network fast enough in a
browser*, and *does seeing the whole board predict winners better than what we have*.

[`2026-08-01b`](2026-08-01b_Research-Agenda.md) is still open at its P3. This agenda neither closes nor
depends on it.

## What success means

1. At 40x40, the new bot beats `alphabeta` at equal wall clock in Chrome, by at least 50 Elo in a common
   field, with a 95% interval that excludes zero.
2. At 12x12 and 20x20 it is no weaker than `alphabeta`, or it hands those sizes to `alphabeta`.
3. The release owner finds it clearly harder to beat at 40x40. Beating bots does not establish this.
4. It is deterministic and replayable, stays inside the bundle limit, and never freezes the page.

## Status

| Phase | Workstream | Depends on | State |
|---|---|---|---|
| P1 | Price a network in Chrome | — | **landed: affordable** |
| P2 | Offline test: does the whole board help? | P1 | **passed, for the network that needs P5's worker** |
| P3 | A lab-only bot around the network | P2 passes | **built; no gain shown over `alphabeta`** |
| P4 | Self-play across board sizes | P3 passes | proposed |
| P5 | More thinking time | P1's numbers | first step measured; no worker built |
| P6 | Human gate and release | P4, P5 | proposed |

---

## Ground truth

### What is known

- **Bots do not collapse at 40x40 against each other.** Small diagnostic batches, 2026-12-22, mirrored
  openings, equal evaluations per turn, approximate 95% intervals:

  | match-up | board | score |
  |---|---|---|
  | `alphabeta@1000` against `chase` | 40x40 | 6 of 6 |
  | `alphabeta@400` against `alphabeta@100` | 20x20 | 56 of 78, 72% [61, 81] |
  | `alphabeta@400` against `alphabeta@100` | 40x40 | 22 of 32, 69% [51, 82] |
  | `puct:eval=learned@250` against `puct@250` | 40x40 | 8 of 18, 44% [25, 66] |

- **Search still pays at 40x40.** Four times the allowance helped about as much as at 20x20. This went
  against the first guess, that extra search matters less on a large board. The samples cannot rule out
  a modest difference.
- **The learned leaf shows no clear benefit at 40x40**, a size it was never fitted on.
- **`eval=learned` never sees the board.** `PositionFeatures` reduces a position to 29 relative numbers,
  and a 497-weight network reads those. Two layouts with the same 29 numbers are the same position to it.
- **Training sizes matter more than features did.** Refitting on the board being played was worth 0.048
  log-loss at 20x20. The four features added in the same phase were worth 0.0039.

### What this agenda overturns

`2026-07-28` ruled that *"any raw-board-plane model input is dead on arrival"* because geometry varies,
and `PositionFeatures`' KDoc repeats it. That is true of a network with a fixed-size input layer. It is
**not** true of a fully convolutional network, which slides the same weights over any board. Whether one
plays *well* at a size it has not seen is a separate question, and P2 measures it.

### What is still a guess

That people win at 40x40 through long-range planning, such as walling off territory well before contact.
It fits the evidence and nothing has tested it. Replays of human wins are the best available check.

---

## The proposed network

A small ResNet with a zoomed-out middle, similar to a U-Net. One set of weights serves every size.

| Stage | Resolution at 40x40 | Purpose |
|---|---|---|
| 1–2 residual blocks, about 16 channels | 40x40 | walls, gaps, squares beside the head |
| 3–4 residual blocks, about 32 channels | 10x10 | long-range planning across the board |
| merge back to full resolution | 40x40 | combine both views |
| move output | squares beside the head | a score for each legal move |
| value output | whole-board average | chance of winning |

**Why the zoomed-out middle.** Each 3x3 layer sees one square further. A plain six-block ResNet sees
about 12 squares each way, and crossing a 40x40 board that way takes about 39 layers. At quarter size
each layer reaches four times as far and costs a sixteenth as much.

**Rough arithmetic at 40x40.** A plain six-block, 32-channel ResNet is about 180 million multiply-adds a
call. The design above is about 29 million. What that means in milliseconds is P1's question.

**Inputs**, one plane each: walls, own body, rival body, both heads, how soon each body square clears,
whether each snake grows next, and the existing "who reaches this square first" map. The last one spares
the network from learning flood fill, which small networks do poorly.

**Size handling.** Sides are padded to a multiple of four with wall. Whole-board readings are averages,
never totals, so their scale does not change with the board.

**Scope.** Two snakes only. With three or more, the bot falls back to `alphabeta`.

---

## P1 — Price a network in Chrome

**Thesis.** The zoomed-out network is cheap enough at 40x40 to call at least a few times per turn.

Time a forward pass with **random weights** in Kotlin/Wasm. It needs no training, and it decides which
networks are worth training at all.

- Networks: zoomed-out at 16/32 channels, a half-width version of it, and the plain ResNet.
- Boards: 12x12, 20x20 and 40x40, over a fixed line of positions, with `uct` as the control.
- Check whether this Kotlin release exposes WebAssembly SIMD. Do not assume it does.
- Compare float arithmetic with small-integer arithmetic. Integers also make results identical across
  platforms, which SW-02 needs.

**Read against:** the 8 ms frame slice today, and about 83 ms per turn at the default 12 turns a second
if P5 moves thinking off the page's main thread.

**Kill criterion.** If the half-width network takes more than 40 ms a call at 40x40, stop this design. The
only survivor is one that calls the network once per turn, and it must be re-argued before P2.

### What P1 actually found

**A network is affordable, with room to spare.** The half-width network costs **2.8 ms** a call at 40x40, which
is inside today's 8 ms slice without a worker. The full zoomed-out network costs 9.6 ms, so it fits only with
P5's worker, or by overrunning the slice a little on the largest board.

Chrome, 2026-12-22, `NetCostBenchmark`: seven passes, entrants interleaved within a pass, over a fixed line of
positions, including the encoding of the board. Milliseconds a call:

| network | multiply-adds at 40x40 | 12x12 median / worst | 20x20 | 40x40 |
|---|---:|---:|---:|---:|
| zoomed-out, half width | 8M | 0.28 / 0.36 | 0.74 / 1.00 | **2.83 / 3.40** |
| zoomed-out | 29M | 0.93 / 1.13 | 2.46 / 3.43 | 9.60 / 13.40 |
| plain ResNet | 182M | 5.12 / 5.69 | 14.08 / 17.63 | 55.44 / 62.80 |
| zoomed-out, small integers | — | 0.98 / 1.22 | 2.57 / 3.65 | 9.91 / 14.50 |
| encoding the board alone | — | 0.02 / 0.04 | 0.06 / 0.15 | 0.26 / 0.50 |
| *control:* `uct@1000`, a whole turn | — | 3.79 / 9.10 | 5.24 / 11.40 | 6.20 / 11.90 |

The control's medians spread **9.9%, 8.7% and 8.8%** from slowest to fastest pass on the three boards, inside the
15% the gate allows.

- **There is no SIMD to use.** A search of the unpacked Kotlin 2.5.0 `stdlib-wasm-js` library finds no 128-bit
  vector type or operation. The compiler has a `WasmV128` type, but nothing found exposes it. These are plain
  scalar loops, so a later release that adds vectors would make every row cheaper.
- **Integers buy nothing.** They are 3-4% dearer even though that row leaves out the resampling steps. This also
  falsifies a premise above: they are **not** needed for SW-02 either, because a forward pass is only `+` and `*`,
  which IEEE-754 already pins to the bit.
- **The plain ResNet is priced out** at 40x40 even with a worker, at 55 ms a call. It stays in P2 as a yardstick.

**Verdict, by the rule fixed in advance: at most 8 ms, so it fits today's frame slice.** P2 proceeds. The full
zoomed-out network is over 8 ms at 40x40 and under 40, so by the same rule it is affordable with P5's worker.

**Added on 2026-12-23: the head P2 settled on.** P2 changed the value head after these timings, so it was timed
in a second run. At 40x40 the full network costs **10.4 ms** (worst 12.9) and the half-width one **3.0 ms**
(worst 4.3); at 20x20, 2.5 and 0.8. The control spread 6.3% and 5.9% on those boards. It spread 15.2% at
12x12, over the limit, so that board's second run does not count.

## P2 — Offline test: does the whole board help?

**Thesis.** A network that sees the layout predicts winners better than the 29 readings, most of all at
40x40 before the snakes meet.

**Data.** Games between existing bots, logged with `--replays all` so draws are kept.

| Use | Boards |
|---|---|
| training | 8x8, 12x12, 16x16, 20x20, 28x28, 40x40, some non-square, some with wall maps |
| held-out sizes, never trained on | 10x14, 24x24, 32x32 |

At the diagnostic batch's speed on ten threads, 2,000 games at 40x40 take roughly 50 minutes and 5,000 at
20x20 roughly 11. Those used allowances of 100 and 400. Stronger play costs proportionally more.

**Models, all on the same games:**

1. the shipped learned evaluator;
2. **the same 29 readings refitted on this corpus**, which is the real baseline: beating only (1) would
   repeat the earlier mistake of crediting a model with what its corpus bought;
3. a plain ResNet, affordable or not, to show whether the zoomed-out middle gives anything up;
4. the zoomed-out network, with and without the "who gets there first" input.

**Measures.** Reported per board size and never pooled, split by whole games, three training seeds each:

- log-loss and accuracy at predicting the winner, separately before and after first contact;
- **move ranking**: how often each model's preferred move matches a much deeper `alphabeta` search. This
  repo has already found that a more accurate number can be a worse guide to moves.

**Gate to P3.** An affordable network beats the refitted baseline (2) at 40x40 by at least **0.02 log-loss**
with an interval that excludes zero, ranks moves at least as well, and is no worse at 12x12 and 20x20. For
scale, adding a hidden layer to the current model was worth 0.023.

**Kill criterion.** If neither network clears that, the layout is not where the missing strength is. Stop,
write it up, and consider P5 on its own.

### What P2 actually found

**Verdict: PASS, for the full zoomed-out network.** Seeing the whole board predicts winners better than the 29
readings, most of all at 40x40. Every row of the gate cleared against the readings refitted on the same games:

| gate row | needed | measured |
|---|---|---|
| log-loss at 40x40 | better by 0.02, interval off zero | better by **0.0305** [0.0241, 0.0369] |
| log-loss at 12x12 | upper end below +0.005 | -0.0196 [-0.0299, -0.0097] |
| log-loss at 20x20 | upper end below +0.005 | -0.0218 [-0.0297, -0.0141] |
| move ranking at 40x40, 4,000 positions | lower end above -2 points | +0.7 [-1.0, +2.4] points |

**Three things this does not say:**

- **The network that passes is not the one that fits today's page.** It costs 10.4 ms a call at 40x40, so it needs
  P5's worker. The half-width network fits the 8 ms slice and **misses** the bar at 40x40: better by
  0.0173 [0.0124, 0.0224], where 0.02 was needed.
- **It is not shown to choose better moves.** It agrees with `alphabeta` at 10,000 evaluations on 49.3% of
  positions, the refitted readings on 48.6%, and picking at random on 37.1%. The interval on the difference
  includes zero.
- **It has not played a game.** At 10 ms a call it gets a handful of calls in a turn where `alphabeta` gets 1,000
  evaluations. Whether better judgement buys back that much search is P3's question.

Log-loss and accuracy on test games, mean of three training seeds. The last three boards were never trained on:

| model | 12x12 | 20x20 | 40x40 | 10x14 | 24x24 | 32x32 |
|---|---:|---:|---:|---:|---:|---:|
| shipped learned evaluator | 0.6254 / 64.2% | 0.6297 / 62.5% | 0.5416 / 72.0% | 0.6157 / 64.0% | 0.6001 / 65.8% | 0.5800 / 68.2% |
| **29 readings, refitted (the bar)** | 0.6032 / 64.6% | 0.6126 / 63.5% | 0.5153 / 73.6% | 0.5945 / 65.0% | 0.5884 / 66.9% | 0.5661 / 69.3% |
| **zoomed-out** | 0.5836 / 65.4% | 0.5907 / 64.8% | 0.4847 / 74.7% | 0.5901 / 65.6% | 0.5628 / 68.6% | 0.5452 / 69.9% |
| zoomed-out, half width | 0.5897 / 65.4% | 0.5964 / 64.5% | 0.4980 / 74.1% | 0.6002 / 63.6% | 0.5700 / 68.1% | 0.5522 / 69.7% |
| zoomed-out, no "who gets there first" | 0.6102 / 63.9% | 0.6272 / 62.1% | 0.5115 / 72.6% | 0.6098 / 63.7% | 0.6063 / 66.2% | 0.5724 / 68.4% |
| plain ResNet | 0.5786 / 65.2% | 0.5897 / 64.5% | 0.4831 / 75.0% | 0.5553 / 66.9% | 0.5610 / 68.8% | 0.5437 / 70.1% |
| zoomed-out plus the 29 readings | 0.5751 / 66.4% | 0.5878 / 65.2% | 0.4802 / 75.1% | 0.5674 / 67.5% | 0.5600 / 68.8% | 0.5414 / 70.6% |

The full network minus the refitted readings. Negative is better; 95% intervals resample whole games:

| board | test games | all positions | before contact | after contact |
|---|---:|---|---|---|
| 12x12 | 580 | -0.0196 [-0.0299, -0.0097] | +0.0025 [-0.0091, +0.0143] | -0.0226 [-0.0339, -0.0121] |
| 20x20 | 567 | -0.0218 [-0.0297, -0.0141] | -0.0068 [-0.0162, +0.0023] | -0.0236 [-0.0319, -0.0155] |
| 40x40 | 594 | -0.0305 [-0.0369, -0.0241] | -0.0436 [-0.0553, -0.0306] | -0.0286 [-0.0354, -0.0218] |
| 10x14 | 680 | -0.0043 [-0.0116, +0.0031] | -0.0102 [-0.0202, -0.0010] | -0.0036 [-0.0114, +0.0042] |
| 24x24 | 527 | -0.0256 [-0.0317, -0.0193] | -0.0052 [-0.0103, +0.0002] | -0.0282 [-0.0348, -0.0213] |
| 32x32 | 528 | -0.0209 [-0.0276, -0.0143] | -0.0235 [-0.0343, -0.0123] | -0.0206 [-0.0278, -0.0135] |

- **The first design was not enough at 40x40.** With the plain averaged head of P1, the network won at 12x12 to
  20x20, only tied at 40x40 on validation games (-0.003), and was worse there before contact. The second round gave
  the head what stands at the two snakes' heads and a predicted count of the squares each will still fill, and
  trained 2.7 times as long. Together that moved 40x40 by 0.025. The two changes were not separated; the reason for
  the first was that an average washes out a lead of a few squares on 1,600.
- **"Who gets there first" has to be handed over.** Without it the network is no better than the readings after
  contact on any board, and clearly worse on three of the six. Before contact it is a different story: at 32x32 and
  40x40 the network without it is the best model here. That is a lead and not a finding, since it was not predicted.
- **The zoomed-out middle gives almost nothing up** where it matters: the plain ResNet is 0.002 better at 40x40
  for over five times the price. The exception is **10x14**, where the full network only ties the readings and the
  plain one wins by 0.039. Neither side of that board divides by four. Padding is the obvious
  suspect and was not tested.
- **The two views add up.** Giving the network the 29 readings as well makes the best zoomed-out model on every
  board, and its move ranking beats the readings' by 2.3 [0.7, 4.0] points. It was not the gate's candidate and its
  price was not measured, but P3 should consider it.
- **The readings had room too.** Refitting them on this corpus was worth 0.019 at 40x40 over the shipped weights.

**Data.** Games between `alphabeta` at 90-120 and 280-350 evaluations, `puct` at 230-280 and `uct` at 380-470, with
mirrored openings. After exact repeats were dropped: 7,929 training games at 40x40 plus 288 with walls, and from
about 1,000 to 5,700 at each other training size. Test games come from their own seeds, and any that repeated a
training or validation game move for move was dropped too.

**Discipline.** Two of the three design rounds were used, on validation games only. The candidate, the bar and the
ranking rule were written down before the test games were scored, once. The bar is the stronger of two ways of
reading the 29-reading model. Without the games between two `alphabeta`s, which never draw a random number and so
could nearly repeat training games, the 40x40 result is -0.0360 [-0.0430, -0.0281]. The intervals cover which games
were drawn, not training luck, but the seeds agree: 0.4849, 0.4845, 0.4848 against 0.5145, 0.5151, 0.5162.

**Limits.** The players are the current bots at modest allowances. Nothing here is about positions people reach.
The trainer lives outside the repository; `net-data` in `:lab` writes what it reads.

## P3 — A lab-only bot around the network

**Thesis.** Better judgement survives being called far less often than `territory` is.

- Inference lives in `:bots`, allocates nothing per call, and uses weights baked in as a string literal.
  About 100,000 small-integer weights is on the order of 100 KB against the 1.5 MiB bundle limit.
- A test pins Kotlin's output to the trainer's on a fixed set of positions. Without it, a mismatch
  yields a bot that is merely mediocre, with nothing failing.
- The network guides a small tree search. A short `alphabeta` check vetoes moves that lose by force.
- It stays in a lab-only registry. No bot id or knob name is frozen until P6.

**Measure** in a common field at **equal wall clock**, separately at 12x12, 20x20 and 40x40, with
`alphabeta`, `puct`, `uct` and `chase`.

**Gate to P4.** At 40x40, level with `alphabeta` or better. Self-play can improve a sound start, but it
should not be used to rescue a broken one.

### What P3's first bot found

**No gain.** `BoardNetBot` lets `alphabeta` strike out proven losses, spends a few network calls on a small PUCT
tree, and plays the best blend of both scores. `:lab` seats it as `net-<file>` from weights in `.lab/net`.

At equal clock in Chrome, where a call costs 1.0, 2.8 and 11.0 ms and `alphabeta` at 1,000 costs 2.9, 5.7 and 20.3 ms
at 12x12, 20x20 and 40x40. Scores against `alphabeta`, 95% intervals resampling mirrored pairs, 2026-12-23:

| board | network bot | `alphabeta` | score | distinct games |
|---|---|---|---:|---:|
| 40x40, first run | 5 calls, 1,000 evaluations | 3,700 | 59.0% [48.7, 69.2] | 78 |
| 40x40, fresh seeds, same settings | same | same | **43.5% [35.1, 51.3]** | 154 |
| 20x20 | 7 calls, 3,500 evaluations | 7,000 | 46.8% [38.2, 55.9] | 110 |

- **The second 40x40 run is the result.** The first chose nothing but did prompt the second.
- **The network alone is very weak.** With `alphabeta` only striking out proven losses it scored 2.5% of 20 games
  at 40x40. Handing over once the snakes are apart made that 30%, and blending the scores about 50%.
- **The control explains the 50%.** The same bot with the network's vote drowned out also scored 50.0%
  [32.5, 67.5] over 40 games. No blend tried was distinguishable from it.
- **It is not a porting fault.** Kotlin and PyTorch agree within 0.00002 on 400 real positions.

**The likely cause, not yet tested:** it learned from finished games between competent bots, so it rarely saw what a
bad move leads to. Predicting who wins is not the same as knowing which move loses. P2's move ranking, a tie with
the readings, was the warning. The test of this is P4's idea: train on games the network plays itself.

## P4 — Self-play across board sizes

**Thesis.** Games between existing bots only teach their habits. Self-play is what can get past them.

- Play with the P3 bot, train on the results, and repeat. Self-play runs the same Kotlin inference that
  ships, and training runs on the local GPU.
- Board sizes are drawn at random from 8x8 to 40x40, maps included, starting small and growing.
- A new generation must beat the previous one **and** hold up against a fixed pool of older bots.
  Match-ups here are not transitive, so beating only the last version can mean going in circles.

P3's measured speed sets the number of games per generation. No estimate is offered before then.

**Kill criterion.** Three generations in a row without a gain at 40x40.

## P5 — More thinking time

**Thesis.** At the default speed there are about 83 ms per turn and bots are sized for 8. Using more of it
is a gain for every searcher, whatever happens to the network.

[`Match.md`](../Match.md#no-worker-and-where-the-seam-would-be) defers Web Workers on purpose, so this
**reopens a recorded decision** and needs the release owner's agreement. Its main rule stays: `Bot`
remains synchronous. The worker would run the bot's whole turn, and the page would poll for the answer the
way it already does for a human player.

- First measure the gain, using larger allowances for `alphabeta` in `:lab`. No worker is needed for that.
- Then measure the worker's own costs: a second copy of the wasm module, startup time and memory.
- Tournaments and high playback speeds keep today's allowances.

It can run before P2 if a quicker improvement is wanted.

### What P5's first step found

**More thinking helps a lot at 20x20, only at 10x on 12x12, and not measurably at 40x40.** Score of `alphabeta`
at a larger allowance against itself at 1,000 evaluations, 2026-12-23, 95% intervals resampling mirrored pairs:

| board | 2,000 | 4,000 | 10,000 | distinct games |
|---|---:|---:|---:|---:|
| 12x12 | 48.3% [39.2, 56.7] | 52.8% [42.5, 63.2] | 73.4% [66.7, 80.2] | 120, 106, 126 of 200 each |
| 20x20 | 56.2% [48.7, 63.3] | 77.3% [71.4, 82.9] | 80.6% [75.0, 85.6] | 154, 152, 160 of 200 each |
| 40x40 | 54.5% [43.9, 65.2] | 57.6% [47.0, 68.2] | 56.9% [44.8, 69.0] | 66 of 66, 66 of 66, 58 of 60 |

- **40x40 is unresolved, not zero.** These intervals still allow a useful gain. Twelve more rounds were planned
  there and stopped during the first, because the session ended and not because of the score.
- This is one bot against its own twin in `:lab`. It says nothing about other opponents or people.
- The worker's costs are unmeasured, and building one still needs the release owner's agreement.

## P6 — Human gate and release

- The release owner plays the finalist and `alphabeta` at 40x40 without being told which is which.
  Record attempts, survival length and how each game ended.
- Choose the permanent bot id and name, register it, and add its golden, contract and ladder tests.
- Update `Bots.md`, `PositionFeatures`' KDoc and `Research-Summary.html`.

**Kill criterion.** If it beats bots but is no harder for a person, it does not ship as the answer to this
agenda. The disagreement is the finding.

---

## Completion gates for P1 and P2

These two phases can run unattended, because both end in a number. **A failed gate is still a completed
phase**: the goal is a trustworthy answer, not a pass. The thresholds are fixed before any result is seen
and do not move afterwards. Where this section and a phase's own text differ, this section wins.

**P1 is done when** all of these are reported:

1. Median and worst milliseconds per call in Chrome for three networks on three boards, over at least five
   passes with no other build or batch running. The run counts only if the `uct` control's median stays
   within 15% across passes.
2. Whether WebAssembly SIMD is available to this Kotlin release, with the evidence, and float against
   small-integer cost for one network.
3. A verdict from the half-width network's median at 40x40: **at most 8 ms** fits today's frame slice;
   **at most 40 ms** needs P5's worker; **more than 40 ms** stops the agenda before P2.

**P2 is done when** all of these are reported:

1. **Data.** At least 2,000 training games at 40x40 and 1,000 at every other training size. Separately, at
   least 500 test games at 12x12, 20x20, 40x40 and each held-out size, from seeds used for nothing else.
2. **Discipline.** At most three rounds of network design, chosen on validation games only. The test games
   are scored once, after the design is frozen.
3. **Results.** Log-loss and accuracy per model and board size, three training seeds, with 95% intervals
   that resample whole games.
4. **A verdict: PASS, FAIL or INCONCLUSIVE.** PASS needs every row below, for a network P1 found affordable,
   against the 29 readings refitted on the same games:

   | Check | Board | Threshold |
   |---|---|---|
   | log-loss improvement | 40x40 | at least 0.02, and the interval excludes zero |
   | log-loss, no worse | 12x12 and 20x20 | upper end of the interval below +0.005 |
   | move ranking, no worse | 40x40, 4,000 positions | lower end of the interval above −2 points |

   Move ranking is agreement with `alphabeta` at 10,000 evaluations. A row whose interval straddles its
   threshold is INCONCLUSIVE: double the test games once, score again, and if it still straddles, call FAIL.

**Both phases also need** `./gradlew build` to exit 0, findings written into this agenda, new files
staged, and nothing committed.

**P3 to P6 are not ready to run unattended.** P3 and P4 need thresholds set from P1 and P2's numbers, P5 needs
a decision about workers, and P6 needs a person to play.

---

## Risks

| Risk | Where it is caught |
|---|---|
| Too slow in a browser | P1, before anything is trained |
| Good at predicting, bad at choosing moves | P2's move-ranking measure |
| Strong at 40x40, weaker on small boards | per-size results everywhere; fall back to `alphabeta` |
| Zooming out hides a one-square gap | the "who gets there first" input and the tactical check |
| Trainer and game disagree | P3's pinned-output test |
| Beats bots, not people | human replays early, P6's blind play |

## How the work is kept separate

- It happens in the main project folder. Nothing else edits, builds or runs there until the phase ends.
- PyTorch goes in its own Python environment outside the repository. It is a training tool only: nothing
  that ships depends on it.
- Browser timings run with no other build or batch active.
- Nothing is committed or pushed unless the release owner asks.

## Decisions for the release owner

1. **Approve P1 and P2**, including the PyTorch install. They stop at the gates above, and later phases are
   decided on their results.
2. **Can you supply replay links for a few 40x40 games you won?** They are used to look for how the bots
   lose, not as training data.
3. **Is a background worker acceptable in principle?** Not needed until P5, but the answer changes how
   large a network P1 should consider.
