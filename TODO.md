# TODO

Planned work, highest priority first. Move an item to [CHANGELOG.md](CHANGELOG.md) when it ships.

## Hard problems

- [ ] **Make the search use its parts.** Two live runs of `clojure -M:bench split`: 4 and 5 of 8,
  against 4 of 8 for the main functions alone. What is left:
  - `choose` never calls `factorial`: its first program is a recursion, and local repair grows a
    call only around a part that is already in the program.
  - A part that only fits its tests poisons the main function: the second search of `prime?`
    returned such a program, and `prime-sum` built on it failed. A part needs a stronger check
    than its own tests before it joins the options.
  - `longest` returns `(collatz n)`, which fits its four tests. Its spec needs a test where the
    longest start is not the last one.
  - The call around a part passed offline for `lcm` and has no live pass yet.
- [ ] **Which forms a solution uses: probed, not sharp.** On 2026-11-26 one request per basic and
  hard spec and per `split` main asked a yes or no question for each catalog form: does a correct
  program use it? Scored against one known answer per spec, at 0.3 or more the mean recall was 0.94,
  with every needed form for 28 of 37 specs and a median of 20 of 46 forms kept. At 0.1 nothing
  is missed and 37 forms stay; at 0.5 only 8 stay and the recall is 0.67. So the answers cannot cut
  the forms a search has to try; at most they rank them.
- [ ] **A stronger search with no model.** `clojure -M:bench flat` passes 6 of 41 functions against
  36 with Jev, so Jev's answers carry this search. That baseline starts from one tiny program and
  its small changes. A search that builds every small program from the inputs upward, and merges
  those that give the same values on the tests, is the fair rival and is not built.
- [ ] **Give a shrink a look when its programs differ in a yes or no.** With `--sure` a cut is undone
  when the programs before and after it give different numbers and Jev backs the number from
  before (the `max` in `longest`). Two programs that differ only in true and false, or only in a
  collection, get no look, and without `--sure` shrink is as before.
- [ ] **The `split` score is about 5 of 8 and its passes move.** Six runs with parts gave 4, 5, 5, 5,
  6 and 5. `prime?`, `lcm` and `choose` each pass in some runs and fail in others, so one run
  cannot show the effect of a change. Compare changes over several runs, or on single functions
  run many times.
- [ ] **See the domain look work live.** It drops a test of Jev's when the best program gives an
  error there and Jev says the input is not of the examples' kind. The probe and a replay
  support it, but no live run has needed it: `choose` passed twice with a guard for k above n.
  Zero inputs are its weak point: Jev called `(lcm 5 0)` and `(longest 0)` outside.
- [ ] **Measure `--plan` on basic, hard and held.** It has one live run, on `split`. The probe says
  the first step stays right on 21 of 29 specs against 22, which is a proxy and not a score.
- [ ] **Let Jev divide: probed, not built.** Several `SPEC` arguments let a person split a hard
  function into parts (`src/cljjev/library.clj`). On 2026-11-26 a split by Jev was probed on the
  mains of the `split` set. Jev picked words of the spec and a shape for a helper (for example
  `prime` and number to true or false), then one question per input asked what the helper returns,
  and an answer at 0.9 or more became a test of the helper.
  - The pick worked: a usable helper for 5 of the 5 mains that have one, none for `lcm` and
    `choose`, whose helper is not named in the prose, and none for 5 of 6 basic specs.
  - The answers gave no wrong test, but tests for only 2 of 5 helpers: `prime?` (13 of 13 sure)
    and the digit sum (13 of 13, ten of them single digits). For the fibonacci numbers and the
    collatz steps Jev was sure of nothing, and its best guesses were wrong (`(fib 3)` as 8 at 0.16).
  - So the open problem is the tests of a helper that returns a number. Other limits seen: a
    helper named by more than three words (`sum of its smaller divisors`), and a helper that
    returns a collection (`palindrome?` needs a reverse).
- [ ] **Push tests down to holes.** After `(if (zero? n) __ __)`, the test `(= 1 (factorial 0))`
  says the first hole is 1. Derive each hole's expected values from the forms above it, so a hole
  is solved and checked alone.
- [ ] **A held-out set of split problems.** The `split` set is the only one, so a change tuned on it
  has no independent check. Several runs are also needed: one run of it is a sample.

## Search quality

- [ ] **Shapes as one-pick options: probed, not built.** On 2026-11-26 one Choice per basic and
  hard spec was asked with and without five templates (fold, list recursion, number recursion,
  loop, every?). A fitting recursion shape sharpened the first pick (`size` 0.27 to 0.59), but it
  also pulled `rev`, `count-evens` and `count-above` off `reduce`, and the fold shape got under
  0.1. Do not add shapes without a rule for when to offer them.
- [ ] **Decide if Jev's tests are the default.** `--sure` adds Jev's sure answers as tests. In two
  live runs of each set it removed every program that only fits its tests on basic, hard and held
  (`power`, `largest`, `dot` passed), lost no pass against the old scores once the second look was
  in, and cost about a fifth more API calls. Open points:
  - One wrong test fails a right program. A second look now drops a number test that Jev leaves
    when it sees the program's number; it has met one wrong test so far. It comes after the
    search has spent its tries (109 calls for `square-sum`), and a wrong yes or no test, or two
    wrong tests, still fail the program.
  - Outside the domain of a spec Jev answers by mathematics: `(= 0 (choose 4 6))`.
  - A function that returns a collection gets no tests, and a number above 40 is not on offer, so
    `(power 2 8)` is never asked. Shrink still covers `power`.
  - `longest` got one test and is still returned as `(collatz n)`.
- [ ] **Repair bugs that need two distant changes.** Local repair fixes a program one small change
  away, or two when the first already brings it closer to passing. Two changes far apart that only
  help together are left to Jev's pair edits, which are few.
- [ ] **Explore near-tied first decisions.** When the top two options of an early decision are within
  a small margin, queue the runner-up as an edit before any Score round, so one unlucky pick cannot
  sink the run. Local repair already covers this for leaves (`<=` vs `<` in `fib`), not for shapes.
- [ ] **Fix the remaining failures:** `take-n` from a `loop` first program, `prime?` and `dot` when
  the first program has the wrong shape, and `spread` on the held-out set.

## Model

- [ ] **A model trained on Clojure code.** Fine-tune or train a model on a Clojure corpus (open
  source libraries, clojure.core, the programs this project finds) so its option probabilities
  reflect idiomatic Clojure. It must keep the policy contract `(fn [state questions] answers)`, so
  it drops in beside `jev/client` and the mock, and be compared with Jev on `clojure -M:bench`
  over several runs.

## Measurement

- [ ] **Measure `--like` live.** It has only a replay on saved programs: 17 of 17 that only fit their
  tests are caught, 3 of 32 right ones are flagged. Not known: how often the next search finds a
  right program, and how many API calls that costs.
- [ ] **More hidden checks.** `checks` in `src/cljjev/bench.clj` has two to four tests per spec; a
  program that fits them by chance still counts as a pass.

## Verification

- [ ] **Check the Lean model against the code.** Generate random programs with the Clojure
  generator and check each one against an executable version of `WellFormed`, so a difference
  between `verify/` and `catalog.clj` / `env.clj` is caught by a test.
- [ ] **Formalize left-to-right filling.** Prove that filling holes left to right with
  `env/context` scopes gives the same programs as the top-down `Gen` relation.

## Engineering

- [ ] **Continuous integration.** Run `clojure -M:test`, `clojure -M:lint` and `clojure -M:fmt` on
  every push once the repository has a remote.
- [ ] **Faster test runs.** Local repair runs programs in batches (`batch/run-batch`), but each
  Jev-built program and each trace still starts its own `bb` process, about 0.2 s each.

## Scope

- [ ] Map literals and `get`/`assoc` in the catalog.
- [ ] Destructuring in `let` and `fn` parameters.
