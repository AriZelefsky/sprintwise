# SprintWise golden tests

Golden tests run a fixed request and compare the result with a reviewed expected result. They are regression tests: when routing code changes, an unexpected journey change is surfaced for inspection instead of silently becoming the new behavior.

SprintWise uses two complementary golden suites.

## 1. Frozen NYC snapshot

These cases exercise real MTA subway, LIRR, station, and street data. OTP 2.9 is the initial comparison oracle. We store a small normalized result rather than comparing raw OTP JSON byte-for-byte, because debug metadata and irrelevant response fields may change without changing the journey.

Hard assertions for real-data cases:

- A journey either exists or intentionally does not exist.
- Every boarded trip is active on the requested service date.
- Boarding and alighting stops occur in legal order.
- Transfers and endpoint modes are plausible.
- Arrival stays within the case's tolerance unless a reviewed update changes the golden result.

Reference assertions, such as an exact route sequence, may require review rather than automatic rejection after the custom router begins finding valid alternatives that OTP did not return.

The normalized OTP baseline is stored at `backend/src/test/resources/golden/otp-real-baseline.json`.

| ID | Date/time | Origin → destination | Purpose | OTP 2.9 reference |
|---|---|---|---|---|
| `NYC-01` | Thu 2026-08-13 08:00 | Van Cortlandt Park → Times Sq | Direct subway | 1 train, 08:02–08:43, 0 transfers |
| `NYC-02` | Thu 2026-08-13 08:00 | Flushing-Main St → World Trade Center | Subway transfer with an indoor walk | 7X → walk → E, 08:05:30–08:54 |
| `NYC-03` | Thu 2026-08-13 10:00 | Coney Island → Flushing-Main St | Long, multi-transfer subway trip | Q → B → F → walk → 7, 10:03–11:39 |
| `NYC-04` | Thu 2026-08-13 10:00 | Rockaway Park → Times Sq | Shuttle, mainline, and egress walk | S → A → walk, 10:09–11:47:12 |
| `NYC-05` | Sat 2026-08-15 10:00 | Inwood → Atlantic Av-Barclays Ctr | Weekend calendar and coordinate access | Walk → 1 → 2 → walk, 10:02:05–11:07:01 |
| `NYC-06` | Sat 2026-08-15 00:05 | Union Sq → Atlantic Av | After-midnight subway service | L, 00:13–00:43 |
| `NYC-07` | Thu 2026-08-13 08:00 | Penn Station → Jamaica | Direct LIRR | Rail, 08:05–08:26 |
| `NYC-08` | Thu 2026-08-13 08:00 | Long Beach → Penn Station | LIRR branch | Rail, 08:24–09:16 |
| `NYC-09` | Thu 2026-08-13 08:00 | Montauk → Penn Station | Infrequent long-distance LIRR with a wider search window | Rail → Rail at Jamaica, 11:29–14:53 |
| `NYC-10` | Thu 2026-08-13 08:00 | Ronkonkoma → Times Sq | LIRR-to-subway inter-feed transfer | Rail → walk → 2, 08:23–09:53 |

These dates are deliberately inside the frozen feeds. Do not update them merely because newer public schedules become available.

**Running them:** `cd backend && mvn verify -Preal-door-to-door`. The first run imports the GraphHopper foot graph into `data/graphhopper-foot/` (about 10 s); later runs load it in under a second. `RealDoorToDoorGoldenIT` plans every case door to door with the production walking and transfer settings, at OTP's default walking speed (1.33 m/s), with no sprint. It prints a comparison table.

### How a real case passes

Three files under `backend/src/test/resources/golden/` work together:

| File | What it holds | How it changes |
|---|---|---|
| `otp-real-baseline.json` | Case IDs, origins, destinations, times, and OTP's stock-settings result (the original Phase 0 baseline) | Only when a case is added |
| `otp-real-bands.json` | Two OTP 2.9 reference runs per case: **cautious** (OTP stock preferences) and **minimal** (0 s transfer slack, walk reluctance 1, no board or transfer cost, wait reluctance 1) | Regenerated only deliberately with `scripts/otp-golden-references.py` against the frozen OTP graph, then reviewed |
| `sprintwise-real-expected.json` | The reviewed SprintWise result per case: arrival, transit route IDs, a review note, and any reviewed allowance with its reason | Only after a human reviews the difference |

Every case must pass all four checks:

1. **Reachable.**
2. **Never later than cautious OTP.** Zero tolerance: even one second later fails. If OTP's stock behavior finds something sooner, SprintWise is missing something.
3. **Not much earlier than minimal OTP.** At most `max(120 s, 3% of minimal OTP's trip)` earlier, unless the case has a reviewed `minimalBandAllowanceSeconds` with an `allowanceReason`. Minimal OTP is not a true lower bound: it times many MTA in-station transfers at 1.5–2× the MTA's published `min_transfer_time` (for example 267 s versus the published 180 s at 74 St ↔ Roosevelt Av). So a correct answer can beat it, but every such case needs a written, verified reason. Never loosen the default margin to make a case pass.
4. **Matches the reviewed SprintWise result:** arrival within 60 s and the same sequence of transit routes. This catches regressions inside the band.

`GoldenFixtureIntegrityTest` (in `mvn test`) checks that all three files cover the same cases, that every allowance has a reason, and that no reviewed result is later than cautious OTP.

### Results reviewed 2026-11-26

These use the provisional settings described below: 60 s station entry/exit, 30 s minimum transfer, 60 s same-stop change.

| Case | Cautious OTP | Minimal OTP | SprintWise | SprintWise route | Allowance |
|---|---|---|---|---|---|
| NYC-01 | 08:43:00 | 08:41:30 | 08:41:30 | 1 → 2 at 96 St | |
| NYC-02 | 08:54:00 | 08:54:00 | 08:46:00 | 7X → MTA 180 s transfer → E (zero spare seconds) | 540 s: OTP times the transfer at 267 s |
| NYC-03 | 11:39:00 | 11:39:00 | 11:34:00 | Q → B → E → MTA 180 s transfer → 7 | 360 s: OTP times Roosevelt Av → 74 St at 267 s |
| NYC-04 | 11:47:12 | 11:26:12 | 11:22:00 | S → A → MTA 180 s Fulton transfer → 3 | 360 s: OTP times Fulton A → 2/3 at 377 s |
| NYC-05 | 11:07:01 | 11:07:01 | 11:02:00 | A → MTA 300 s Port Authority → Times Sq transfer → Q | 360 s: OTP times transfers into Times Sq (R16) at 364 s |
| NYC-06 | 00:43:00 | 00:43:00 | 00:43:00 | L | |
| NYC-07 | 08:26:00 | 08:26:00 | 08:26:00 | LIRR | |
| NYC-08 | 09:16:00 | 09:16:00 | 09:16:00 | LIRR | |
| NYC-09 | 14:53:00 | 14:53:00 | 14:53:00 | LIRR → LIRR (7 min change at Jamaica) | |
| NYC-10 | 09:53:00 | 09:51:00 | 09:51:00 | LIRR → street walk at Penn → 3 | |

**NYC-04 investigation.** Cautious OTP arrives 28 minutes later for two reasons:

- At Broad Channel it adds its 2-minute slack *on top of* the MTA's 180 s rule. It catches the 10:22:30 A with 90 s of slack but not with 91 s; at the default 120 s it waits for the 10:42:30 train.
- Minimal OTP catches that train, but times every change off the A (Chambers, Park Place, Fulton) at 377–453 s.

Turning off OTP's stair penalties (`stairsTimeFactor` and `stairsReluctance` both 1.0) changed none of these numbers.

**Provisional settings.** These will be redefined in Phase 4:

- `stationEntryExitSeconds` (60 s): fixed time for stairs and fare control at each station end of a *street* walk. Added once to access and egress walks, and twice to street transfers between different stations. It is skipped when the endpoint is the station itself (a routed walk under 1 m), which is how the golden coordinates name stations.
- `minimumTransferSeconds` (30 s): a floor on every change of vehicle, including the MTA's 0 s cross-platform rules. Timed (held) transfers are exempt.

## 2. Synthetic exact-answer network

The miniature feed at `backend/src/test/resources/fixtures/synthetic-gtfs/` is not intended to resemble the complete subway. It creates situations whose correct answer is known exactly. `mock-graphhopper-footpaths.csv` replaces GraphHopper in these tests so street routing cannot make the result nondeterministic.

Shared speed configuration:

- `vWalk = 1 m/s`
- `vSprint = 3 m/s`
- Access `START → A` is 240 m: 240 seconds walking or 80 seconds sprinting.
- Transfer `B_RED → B_BLUE` is 120 m: 120 seconds walking or 40 seconds sprinting.
- Egress `C → END` is 180 m: 180 seconds walking or 60 seconds sprinting.

| ID | Request | Exact expected result | Behavior proved |
|---|---|---|---|
| `SYN-01` | `START → END`, Wed 2026-08-12 07:56:30, sprint budget 0 | `RED_LATE → BLUE_LATE`, arrive 08:33:00, sprint 0 s | Basic access, transfer, egress, and timetable search |
| `SYN-02` | Same request, sprint budget 120 s | Sprint access 80 s and transfer 40 s; `RED_EARLY → BLUE_EARLY`; arrive 08:18:50 | Sprint catches two earlier trains and saves 14m10s |
| `SYN-03` | Same request, sprint budget 100 s | Selected result is the no-sprint `SYN-01` result | Budget does not recharge on the first ride; an 80 s access sprint cannot fund the 40 s transfer sprint (see the Phase 6 note below) |
| `SYN-04` | `A → END`, Thu 2026-08-13 08:01:30, sprint budget 60 s, minimum payoff 5 min | `DIRECT_SLOW`, choose normal egress, arrive 08:28:00 | A 60 s egress sprint saves only 2 minutes and is not recommended |
| `SYN-05` | `START → B_RED`, Wed 2026-08-12 07:55:00, sprint budget 120 s | `RED_EARLY`, arrive 08:05:00, sprint 0 s | Sprint and walk catch the same train, so the higher-sprint label is dominated after boarding |
| `SYN-06` | `A → C`, service date Thu 2026-08-13 at 23:59 | `NIGHT`, depart at GTFS 24:05 and arrive at GTFS 24:15 / civil Fri 00:15 | GTFS times greater than 24:00 |
| `SYN-07` | `A → C`, Thu 2026-08-13 at 11:59 | `SPECIAL_ONLY`, arrive 12:10 | `calendar_dates.txt` addition is honored |
| `SYN-08` | `A → C`, Fri 2026-08-14 at 11:59 | No `SPECIAL_ONLY` trip | Exception-only service does not leak to other dates |
| `SYN-09` | `A → C`, Sat 2026-08-15 at 09:59 | `WEEKEND_ONLY`, arrive 10:15 | Weekend calendar filtering |

## How these become executable

The cases exist before the engine so every phase has an agreed target. They become automated incrementally:

1. Phase 1 loads the synthetic GTFS and asserts calendars, departures, and `24:xx` parsing. *(Done.)*
2. Phase 2 asserts the ride-only portions and journey backtrace. *(Done.)*
3. Phase 3 injects `mock-graphhopper-footpaths.csv` and asserts access, transfer, and egress timing without GraphHopper. *(Done: `SyntheticDoorToDoorGoldenTest`.)*
4. Phase 6 enables the sprint assertions and label dominance cases.
5. The real NYC suite remains an integration/regression suite against the frozen data. *(Executable since Phase 3; see above.)*

**Time-only cases asserted since Phase 3** (`SyntheticDoorToDoorGoldenTest`, run by `mvn test`). The mock footpaths are already platform-to-door distances, so these cases run with the station entry/exit allowance set to 0. A separate test checks that the allowance adds 60 s to access and 60 s to egress.

| Case | Request | Asserted result |
|---|---|---|
| `SYN-01` | `START → END`, Wed 07:56:30, 1 m/s | Access 240 s, `RED_LATE`, transfer 120 s, `BLUE_LATE`, egress 180 s; arrive 08:33:00 |
| `SYN-01` at 2 m/s | Same | Walks 120 / 60 / 90 s; `RED_EARLY` but still `BLUE_LATE` (08:06:00 misses 08:05:50); arrive 08:31:30 |
| `SYN-01` at 3 m/s | Same | Walks 80 / 40 / 60 s; `RED_EARLY → BLUE_EARLY`; arrive 08:16:50 |
| `SYN-04` (time-only) | Stop `A → END`, Thu 08:01:30, 1 m/s | `DIRECT_SLOW`, egress 180 s, arrive 08:28:00 |
| `SYN-05` (time-only) | `START →` stop `B_RED`, Wed 07:55, 1 m/s | Access 240 s, `RED_EARLY`, arrive 08:05:00 |
| Parent station | Stop `B_STATION → C`, Wed 08:04 | Boards from the `B_BLUE` platform: `BLUE_EARLY`, arrive 08:15:50 |

The 3 m/s row is the time-only twin of `SYN-02`: a uniformly fast walker catches both early trains. `SYN-02` itself (sprint only where needed, normal egress, arrive 08:18:50) needs Phase 6.

**Phase 6 note (revised sprint model).** The plan now uses *minimum sprint to catch* rather than all-or-nothing sprints per walk, with `s = (d − T·vWalk) / (vSprint − vWalk)` for a walk of `d` meters and `T` available seconds. That changes `SYN-02` and `SYN-03`, and both must be re-reviewed before they are enabled:

- Catching `RED_EARLY` (08:00:00) from 07:56:30 over 240 m needs `(240 − 210) / 2 = 15 s` of sprint, not 80 s.
- Catching `BLUE_EARLY` (08:05:50) after alighting at 08:05:00 over 120 m needs `(120 − 50) / 2 = 35 s`, not 40 s.
- So `SYN-02` becomes: 50 s of sprint in total, same trips, arrive 08:18:50.
- `SYN-03` (budget 100 s) would then *succeed*, so its stated expectation no longer holds. To keep testing non-recharge, change its budget to 40 s: the 15 s access sprint leaves 25 s, which cannot fund the 35 s transfer. The sprinting rider still ends up on `BLUE_LATE` at 08:33:00, no better than not sprinting. Spending the leftover 25 s on the egress would save only 50 s, which the payoff policy suppresses. So the selected result stays the no-sprint `SYN-01` plan. Re-derive and review this before enabling it.
- Add a pure partial-sprint case, for example "sprint 30 s of a 4-minute walk".

Never regenerate expected results automatically as part of a normal test run. A changed result must be inspected and explicitly accepted.
