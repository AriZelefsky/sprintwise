# SprintWise routing engine: build plan

Custom RAPTOR search in the Java backend. GraphHopper owns pedestrian pathfinding, distance, geometry, and snapping. SprintWise applies the user's walk and sprint speeds to those paths. Custom GTFS indexing owns all transit rides. OTP is a **regression oracle in tests only**, not part of the product.

Build incrementally. Each phase must compile, run, and pass its own checks before the next phase starts. Do not attempt the full stack in one pass.

*Plan revised 2026-11-26, after Phase 3 (door-to-door, time-only) was completed. The revision changes the sprint model, drops OTP from the product path, pulls reliability and live data forward, and adds a realism/performance phase before multi-criteria search. Reasons are given inline.*

---

## Where we are

| Phase | Scope | Status |
|---|---|---|
| 0 | Frozen data snapshot, Java 25, OTP for comparison, golden queries | Done |
| 1 | GTFS loading, validation, calendars, timetable index | Done |
| 2 | Transit-only RAPTOR between exact stops | Done |
| **3** | **Door-to-door, time-only: GraphHopper walks + station/cross-feed transfers** | **Done 2026-11-26**: all 10 NYC goldens route; none later than OTP |
| 4 | Realism and performance hardening of time-only search | **In progress**: 4.1 done (22 NYC plus 10 personal golden trips; 4 personal trips are known failures awaiting 4.3/4.4); 4.2 done (station snap report; found an OSM coverage gap); 4.3 done (walks use OSM station entrances); 4.4 in progress (station types from the MTA dataset; PER-08 is the one known failure); 4.5 done (p95 69 ms against a 300 ms budget) |
| 5 | Multi-criteria McRAPTOR (several itineraries) | |
| 6 | Sprint dimension in search (partial sprints) | |
| 7 | Sprint payoff policy and no-sprint baseline from our own engine | |
| 8 | Reliability margins and GTFS-Realtime | |
| 9 | Product `/plan` API and minimal frontend | |
| 10 | Operations: CI goldens, data refresh, deployment | |
| 11 | City portability: fork, plug in another city's data, add goldens, run | Planned; can start any time after Phase 4 |

The current implementation is described file by file in `CURRENT-ARCHITECTURE.md`.

---

## Big picture

### What we are building

A multimodal trip planner that finds **Pareto-optimal** journeys under:

- **Arrival time**: when you reach the destination.
- **Sprint seconds spent**: journey-wide and capped.
- **Boardings**: implicit in RAPTOR rounds.

Walk legs are measured by **GraphHopper** on `data/nyc-metro.osm.pbf` and timed by SprintWise's speed model. Ride legs come from **GTFS** (`data/gtfs/mta/`, `data/gtfs/lirr/`). Search nodes are boardable GTFS stops plus the origin and destination; street vertices live inside GraphHopper.

For the first sprint version, the sprint budget is **journey-wide and non-rechargeable**: sprint seconds spent on an access, transfer, or egress walk stay spent for the rest of the journey. Recharge is post-MVP.

### Portability goal

Someone should be able to **fork this repo and run it for another city** by:

1. Replacing (or adding to) the data loading: that city's GTFS feeds, an OSM extract, and optionally a station-details source.
2. Cleaning that data into SprintWise's documented input forms.
3. Writing that city's golden trips.
4. Running it, with no Java changes.

The routing engine is already city-neutral. What stands in the way today is New York specifics in code and config. Phase 11 removes them. Until then, new code should not add more: no feed IDs, agency names, or city-specific rules in Java.

### Data snapshot policy

The OSM and GTFS files are a **fixed local snapshot**. Do not rerun `scripts/download-data.sh` during normal development or silently replace these files: golden queries and regression results must keep using this snapshot. Derived caches built *from* the snapshot (`data/graph.obj` for OTP, `data/graphhopper-foot/` for GraphHopper) may be rebuilt at any time. A deliberate data refresh is a Phase 10 workflow with golden re-review.

### What we are not building

- A fork of OpenTripPlanner, or OTP inside the product request path.
- A fork of otp-react-redux as the UI.
- Street-level routing inside RAPTOR rounds. GraphHopper is called for footpaths, and transfer footpaths are precomputed at startup.

### Reference material (read, do not fork)

| Source | Use for |
|--------|---------|
| [pyraptor](https://github.com/OTP/pyraptor) | RAPTOR round loop, marking, bags, journey backtrace |
| [Cata-Dev/RAPTOR](https://github.com/Cata-Dev/RAPTOR) | McRAPTOR criteria and Pareto dominance structure |
| McRAPTOR paper (Delling et al.) | Multi-criteria bags theory; rRAPTOR for departure windows |
| GraphHopper docs | Embedded foot routing, custom models, shortest-path trees |
| OTP (running locally) | Regression comparison on golden queries only |

---

## Architecture

```
                        POST /plan  (Phase 9; today POST /debug/plan)
                                   |
                            JourneyPlanner
             origin/destination: coordinates, stops, or stations
                 |                  |                    |
       access walks (GH)     RAPTOR rounds        egress walks (GH)
                 |          + RaptorTransferGraph        |
                 |          (GTFS rules, in-station,     |
                 |           street + cross-feed walks)  |
                 +------------------+--------------------+
                                    |
                      journey reconstruction (ride + walk legs)
                                    |
              SprintPolicy (Phase 7): best-with-sprint vs best-without
                                    |
                      response: plan, no-sprint baseline, savings

   Inputs:  data/gtfs/{mta,lirr}  ->  GtfsIndex -> RaptorNetwork
            data/nyc-metro.osm.pbf ->  GraphHopper foot graph (data/graphhopper-foot)
   Tests:   OTP 2.9 normalized results (otp-real-baseline.json) for comparison
```

### Single source of truth

| Concern | Authority |
|---------|-----------|
| Pedestrian path, meters, geometry, snapping | **GraphHopper** |
| Walk and sprint duration on a path | **SprintWise speed model** (`vWalk`, `vSprint`) |
| Ride times, trips, calendars | **GTFS index** |
| Published transfer times | **GTFS `transfers.txt`**, converted to an equivalent distance at the reference speed |
| "Standard plan" baseline `T₀` | **SprintWise engine with sprint disabled**, same speed and map (Phase 7) |
| Optimal sprint-aware plan | **SprintWise engine** |
| Regression comparison | OTP results stored in tests; never used at runtime |

**Change from the original plan:** `T₀` was going to be an OTP itinerary with its walks re-routed and re-timed. The engine's own no-sprint optimum is a fairer baseline: same speed model, same map, same transfer rules, and no second server in production. The old Phase 5 ("OTP baseline with GraphHopper reprice") is dropped.

---

## Search model

### Implemented in Phase 3 (time-only)

**Labels.** Each boardable stop keeps two best arrivals, a vehicle arrival (`RIDE`) and an on-foot arrival (`ACCESS` or `TRANSFER`). This is the original plan's `didWeJustWalk` flag, made structural:

- An `ACCESS` label (round 0) or a `TRANSFER` label just walked, so its next move must be a ride.
- A `RIDE` label may take one transfer walk or one egress walk.
- Walks never chain: no transfer after a transfer, and no egress walk straight after an access or transfer walk. An exact destination stop may be reached on foot after a ride.
- Round *N* boards from labels improved in round *N−1*. One uninterrupted ride is one round, whatever its length.
- Only strictly earlier arrivals create new states. Ties keep fewer boardings, then a deterministic order.

**Transfer policy** (built once at startup by `TransferGraphBuilder`). For two different boardable stops:

1. A GTFS rule naming those exact stops wins over one naming their parent stations. Type 2 (`min_transfer_time`) becomes an edge of `min_transfer_time × gtfsReferenceSpeed` meters, so it scales with the user's speed like any other walk. Type 1 (timed, stop-level) is a zero-length edge. Type 3 forbids the transfer. Type 0 adds no constraint.
2. Platforms of one parent station with no rule: `defaultInStationTransferSeconds` (120 s) at the reference speed.
3. Different stations within 500 m in a straight line, including MTA↔LIRR: a GraphHopper path of at most 800 m. Station pairs that already have any GTFS rule are not street-routed.

**Same-stop reboarding** needs `defaultSameStopReboardSeconds` (60 s) at the reference speed, or the stop's own type-2 rule (LIRR Jamaica `102,102,300`). An MTA parent-level self rule (`101,101,180`) counts as a platform change, not a same-platform penalty. LIRR's 417 trip-to-trip timed transfers waive the slack for the named trip pair.

**Provisional realism constants** (to be replaced in Phase 4):

- Station entry/exit at each station end of a street walk: `stationEntryExitMeters` (66.5 m equivalent distance, which scales with speed) plus `stationEntryExitFixedSeconds` (10 s fare gate), 60 s in total at 1.33 m/s. It is added once for access and egress and twice for a street transfer between stations, and skipped when the endpoint is the station itself. Every station uses this "normal underground" value until 4.4 assigns station types (`docs/STATION-ACCESS-ASSUMPTIONS.md`).
- `minimumTransferSeconds` (30 s) floors every change of vehicle except timed transfers, including the MTA's 0 s cross-platform rules.

**Access and egress.** Candidate stops lie within 1,000 m in a straight line. Each is routed by GraphHopper (path at most 1,600 m) and timed with the user's speed. Stops sharing one coordinate share one routed path. A walk-only itinerary is offered for endpoints up to 3 km apart. A stop or parent station can be used as an endpoint with no walk.

**Display.** Access walks are shown leaving as late as still catches the first boarded trip. Waiting is the gap between legs.

### Sprint model (Phase 6): revised

The original plan offered each walk two branches, walk all of it or sprint all of it. That cannot express the product promise ("sprint for 60–90 seconds to catch it"), and it overstates sprint cost. **Replace it with minimum-sprint-to-catch:**

- For a walk of `d` meters that starts at `t₀`, a candidate departure at `t_dep` gives the rider `T = t_dep − t₀ − buffer` seconds.
- If `d / vWalk ≤ T`, no sprint is needed.
- Otherwise the sprint seconds needed are `s = (d − T·vWalk) / (vSprint − vWalk)`. The departure is feasible only if `s ≤ T` (that is, `d ≤ T·vSprint`) and `sprintUsed + s ≤ budget`.
- Labels become a Pareto bag over `(arrival, sprintUsed)` per stop, per round, per kind. A label dominates another if it arrives no later and has used no more sprint, with one strict improvement.
- When boarding from an on-foot label, the router considers the trip the walk normally catches and, within budget, earlier trips reachable by partial sprint. Each produces a label with its own `sprintUsed`.
- Riding and waiting never change `sprintUsed`. There is no recharge in this version.
- Egress sprints never catch anything; they only shave arrival time linearly. They are computed, but Phase 7 normally suppresses them.
- GTFS-derived transfer meters let sprint apply to published transfers. Some of `min_transfer_time` is stairs and crowds, so Phase 4 decides whether to cap sprint on GTFS-derived edges.

### Sprint payoff policy (Phase 7)

- `bestNoSprint` is the best destination label with `sprintUsed == 0`. That label is also the baseline `T₀`.
- `bestAny` is the best destination label overall.
- Recommend the sprint plan only if `bestNoSprint.arrival − bestAny.arrival ≥ minSprintPayoff` (configurable, for example 5 minutes).
- Strip any sprint segment that does not change which trip is boarded (a counterfactual replay without it).
- Keep sprints that both shorten the walk *and* catch an earlier trip. The headline saving is the time gained beyond the walk speed-up itself.

### Station entry/exit: equivalent distance plus fixed time (decided 2026-11-27)

Getting into or out of a station is split in two (values per station type in `docs/STATION-ACCESS-ASSUMPTIONS.md`):

- **Distance part.** Stairs, passageways, and escalators, stored as an equivalent walking distance at 1.33 m/s. It scales with the rider's walking speed, and **Phase 6 sprinting may shorten it** like any other walk: it is just more meters at the station end of a walk, so no special case is needed in the search.
- **Fixed part.** Fare gate, elevator wait and ride. It is never shortened.

For a walk with a fixed part `f`, the sprint rule simply has `T − f` seconds of moving time available (see the sprint model above). This replaces the earlier idea of a separate "rushed entry/exit" lower limit: hurrying into a station is sprinting, budgeted and subject to the payoff rule.

### Rushed connections (Phases 6–8): planned

Today every non-timed change of vehicle needs at least `minimumTransferSeconds` (30 s), even a true cross-platform change the MTA publishes as 0 s (Queensboro Plaza N/W ↔ 7). That comfortable minimum throws away exactly the tight connections SprintWise exists to find. A change of vehicle is mostly fixed time (doors, stepping across), not distance, so it cannot be sprinted. It gets its own rush rule instead.

**Design: one search, planned at the rush time, with each rush remembered.**

- **The search uses the rush time as its limit.** A change of vehicle needs at least `rushTransferSeconds` (10 s) instead of 30 s. That is the only limit the router enforces for it.
- **No second option is carried.** The router does *not* keep a comfortable version and a rushed version of the journey side by side, and rushing is *not* a search criterion. There is one journey per search state, exactly as today, just computed with the rush time.
- **Rushes are remembered, not optimized.** Whenever the chosen journey uses less than the comfortable 30 s at a connection, that point is marked as rushed on its leg, with the time it actually allows. Labels carry these marks through reconstruction. If two arrivals tie, the one with fewer rushes is preferred, but only as a tie-break.
- **The app warns the rider.** The response lists every rushed connection along the route, for example "Rush: cross the platform at Queensboro Plaza (10 s)". It can also give a summary such as "2 rushes on your route, so get a move on."
- **Trade-off, accepted deliberately.** Because the search always plans with the rush time, it will use a rush whenever that gives the earliest arrival, even if it saves little. The warnings are how the rider is told.
- **Calibration (Phase 4.4).** The comfortable value only decides what counts as "rushed".
- **Data caveat.** One GTFS stop ID can span several platforms or levels (7 Av), so a 10 s rushed change there may be physically impossible. Such stops need a higher rush minimum, from a curated list or OSM platform mapping.
- **Live data (Phase 8)** can say how risky a rushed connection is (for example, the connecting train is running late). It refines the warning wording; it does not add a second option.
- **Not the same as sprinting.** Sprinting (Phase 6) is a budgeted search criterion with a payoff rule over walking distance, including station distance. Rushed connections are neither: they are a fixed lower limit plus a warning.

### Reliability (Phase 8): new

Sprint advice lives entirely in tight connections, which is where static schedules and the station model are least accurate. Before sprint advice reaches users:

- **Platform access buffer.** Walks end at a station's coordinate. Getting from the street to a platform (stairs, fare control) takes 30–120 s, about the size of a sprint's margin. Phase 4 models station entrances; Phase 8 adds per-station or per-mode buffers.
- **Catch margin.** Never advise a sprint whose scheduled margin is under a configurable threshold.
- **GTFS-Realtime.** MTA subway and LIRR trip updates apply live delays and cancellations at query time. This moves forward from the original "much later".

---

## Golden queries

Maintain the two suites in `docs/golden-queries.md`:

- **Frozen NYC goldens.** Real MTA/LIRR/OSM. Each case is bracketed by two OTP 2.9 runs: never later than cautious OTP, and not much earlier than minimal OTP without a reviewed allowance. It must also match a reviewed SprintWise result. Run with `mvn verify -Preal-door-to-door`.
- **Synthetic exact-answer goldens.** A tiny GTFS feed plus `mock-graphhopper-footpaths.csv`. They run in `mvn test`.
- **Personal-experience goldens.** Real trips the owner makes. They are currently checked against OTP; they are moving to **hard-coded, real-life-tested solutions** from the owner's experience.

Real-world golden testing therefore uses both **OTP baselines** and **hard-coded, real-life-tested scenarios**. Where the two disagree, real life wins.

Every phase ends by running both and recording:

- Does every case return a plausible itinerary?
- Is it no later than cautious OTP, not much earlier than minimal OTP (or covered by a reviewed allowance), and does it match the reviewed SprintWise result?
- Any snap warnings?
- Do all synthetic cases enabled so far match exactly?

---

## Build order

Each phase: **goal → build → done when → explicitly defer**.

### Phases 0–2: done

- **Phase 0.** A frozen OSM and GTFS snapshot, Java 25 everywhere, OTP 2.9 for comparison, the golden query suites, and synthetic fixtures.
- **Phase 1.** Independent MTA and LIRR loading through OneBusAway into immutable SprintWise models. Validation with structured diagnostics, calendars, extended (`24:xx`+) times, DST, a binary-searched timetable index, and debug endpoints.
- **Phase 2.** A composite RAPTOR network over both feeds, a service-aware pattern scanner, marked-stop rounds, journey reconstruction, and `POST /debug/raptor`.

### Phase 3: door-to-door, time-only: done

**Goal:** real walks and real transfers, so every golden query routes end to end. No sprint yet.

*Revised from the original Phase 3:* station transfers from `transfers.txt` moved here from the old Phase 8, because without them most golden queries cannot route at all.

**Built:**

- A startup fix: config paths bind as plain filesystem paths, so `mvn spring-boot:run` works with the documented `../data/...` defaults.
- `transfers.txt` loaded and validated, including trip-specific timed transfers.
- An embedded GraphHopper 11.1 foot graph (`GraphHopperFootpathRouter`, built in about 9 s the first time, then loaded from `data/graphhopper-foot/` in under 1 s) with a speed-independent path cache.
- `RaptorTransferGraph`: GTFS rules, in-station defaults, and street transfers between stations within 500 m, including MTA↔LIRR. The frozen snapshot gives 3,990 edges (2,404 GraphHopper, 1,522 GTFS, 64 in-station default), built in about 0.2 s.
- The router extended with access, egress, transfer walks, same-stop slack, and timed transfers. Called with no transfer graph, it still behaves exactly as Stage 2 did.
- The pattern scanner switched to epoch-second integer arithmetic with cached calendars, for the same results (real-feed scanner tests unchanged).
- `JourneyPlanner` plus `POST /debug/plan`, taking coordinates, stops, or parent stations, with a per-request walking speed.

- Golden bracketing, added after Phase 3. Each NYC case must be **never later than cautious OTP** (stock settings, zero tolerance), **not much earlier than minimal OTP** (no slack, reluctance, or board cost; reviewed per-case allowances with reasons), and must **match a reviewed SprintWise result**. Details are in `docs/golden-queries.md`.
- Provisional realism settings: station entry/exit at each station end of a street walk (60 s at 1.33 m/s, since 2026-11-27 split into 66.5 m of equivalent distance plus 10 s fixed), and a 30 s minimum on every non-timed change of vehicle.

**Results (frozen snapshot, 1.33 m/s, no sprint, reviewed 2026-11-26):**

| Case | Cautious OTP | Minimal OTP | SprintWise | SprintWise route | Review |
|---|---|---|---|---|---|
| NYC-01 | 08:43:00 | 08:41:30 | 08:41:30 | 1 → 2 at 96 St | Equals minimal OTP |
| NYC-02 | 08:54:00 | 08:54:00 | 08:46:00 | 7X → E (MTA 180 s at 74 St) | Zero spare seconds; OTP times that transfer at 267 s |
| NYC-03 | 11:39:00 | 11:39:00 | 11:34:00 | Q → B → E → 7 | 60 s change at 7 Av (one GTFS stop for a multi-level station); OTP times Roosevelt Av → 74 St at 267 s |
| NYC-04 | 11:47:12 | 11:26:12 | 11:22:00 | S → A → 3 (MTA 180 s at Fulton) | Investigated: OTP's 2 min slack stacks on the MTA's 180 s at Broad Channel (−21 min); OTP times Fulton at 377 s |
| NYC-05 | 11:07:01 | 11:07:01 | 11:02:00 | A → Q (MTA 300 s Port Authority → Times Sq) | OTP times transfers into Times Sq R16 at 364 s |
| NYC-06 | 00:43:00 | 00:43:00 | 00:43:00 | L | Exact |
| NYC-07 | 08:26:00 | 08:26:00 | 08:26:00 | LIRR | Exact |
| NYC-08 | 09:16:00 | 09:16:00 | 09:16:00 | LIRR | Exact |
| NYC-09 | 14:53:00 | 14:53:00 | 14:53:00 | LIRR → LIRR | Exact; the 7 min Jamaica change clears the 300 s rule (no timed waiver needed) |
| NYC-10 | 09:53:00 | 09:51:00 | 09:51:00 | LIRR → street walk at Penn → 3 | Equals minimal OTP |

Each door-to-door query takes about 50–180 ms on a laptop. Server startup with both feeds and the GraphHopper graph is about 5 s.

**Known gaps carried into Phase 4:**

- Station entry/exit (60 s at 1.33 m/s) and the transfer floor (30 s) are provisional constants, not measured values.
- SprintWise uses the MTA's published transfer times with zero spare seconds (NYC-02). A reliability margin on top is Phase 8 policy.
- One GTFS stop ID can cover several platforms or levels (7 Av in NYC-03), and the 60 s same-stop change does not know that.
- Walks end at station coordinates, not entrances.
- Access and egress use one GraphHopper route per candidate coordinate rather than a one-to-many search.
- There is no target pruning.
- Only one itinerary is returned.

### Phase 4: realism and performance hardening (time-only)

**Goal:** make time-only answers trustworthy and fast *before* multiplying the label space with McRAPTOR and sprint. Every later phase inherits these numbers.

**Build:**

- **4.1 More golden cases: done 2026-11-26.** NYC-11 to NYC-22 cover:
  - LIRR ↔ subway at Penn, Grand Central, Jamaica, and Atlantic Terminal;
  - Labor Day; a Sunday 2 am trip; the Rockaway branch split;
  - a ~900 m access walk; a walk-only trip;
  - the Queensboro Plaza cross-platform change; the Saturday G; the PM-peak 6 → 4.

  All 22 pass the four checks; 11 carry reviewed allowances. Findings carried into the rest of Phase 4:
  - station-point origins get 0 s access, about 1.5–2.5 minutes optimistic (4.3);
  - the Penn LIRR ↔ 8 Av A/C/E concourse time is uncertain, 243 s against OTP's 636 s (4.3/4.4);
  - Queensboro Plaza is the first real test case for rushed connections (Phases 6–8).
- **Personal-experience goldens (PER-01 to PER-10).** Lawrence Woodmere Academy ↔ Yeshiva University, PwC (300 Madison Ave) ↔ Gourmet Glatt Woodmere, and Yeshiva University → 1 New York Plaza. **PER-04, PER-06, PER-07, and PER-08 are deliberate known failures:** they are later than cautious OTP, and by owner decision they get no exception. Phase 4.3/4.4 is done only when they pass. Two verified causes:
  - the 60 s station allowance applies even at open-air LIRR platforms; at Woodmere it makes PER-07 miss the 07:22 train;
  - GraphHopper joins the Woodmere LIRR stop to a street about 100 m further than OTP's platform link.
- **4.3 Station entrances: done 2026-11-27.** General rules, applied to every station and every request (nothing is tuned per station or per test):
  - **Reading.** At startup SprintWise reads every OSM `railway=subway_entrance`, `railway=train_station_entrance`, and `public_transport=entrance` node from the frozen extract: 2,891 nodes, about 1 s, cached in `data/station-entrances.csv`.
  - **Matching.** Each entrance goes to its **nearest station only**, within 150 m. On the frozen snapshot 2,591 are matched and 583 of 622 stations have entrances. Matching is by location because OSM tags the Grand Central Madison and Penn LIRR entrances as subway entrances.
  - **Access and egress.** Walks go to the station's best entrance: the 3 nearest the endpoint are routed and the shortest wins, plus the station allowance. Stations without entrances fall back to their platform point.
  - **Street transfers between stations** go entrance to entrance (the two entrances facing the other station on each side), plus 2 × allowance.
  - **"At the station" is unchanged.** An endpoint within 1 m of a station's point is already at the station: no walk and no allowance.
  - **A bug found and fixed while doing it.** Sharing entrances between stations within 25 m of each other gave separate stations a common entrance, so Chambers St A/C/E → 1/2/3 and Penn LIRR → 34 St-Penn became 0 m transfers. Fixed by matching each entrance to its nearest station only, and by never routing a transfer from an entrance to itself.
  - **Golden effect.** PER-06, PER-07, and PER-08 now pass the strict rule. PER-07 catches the 07:22 at Woodmere: its walk dropped from 530 m to 382 m via Woodmere's mapped entrance, and it arrives 08:17:44 instead of 08:41:35. **PER-04 still fails, by 18 s,** solely because of the 60 s exit allowance at Woodmere's open-air platform (4.4). Fourteen reviewed results changed; each new allowance has a verified reason (Penn concourse, Chambers street change, South Ferry's deep exit, Grand Central Madison).
- **4.4 Station types: done 2026-11-27.** Every station's entry/exit time now comes from its type: the MTA Subway Stations dataset for subway stations, an open-air default for the LIRR, and hand-checked overrides (`docs/STATION-ACCESS-ASSUMPTIONS.md`). On the goldens:
  - PER-04 now passes (Woodmere is open-air, 15 s).
  - **PER-08 is the one known failure:** Grand Central Madison's assumed 240 s makes it 72 s later than cautious OTP. This awaits the owner's real-life time, and the value is not tuned to pass.
  - PER-02 catches the 15:36 at Woodmere with zero spare seconds, 42 min earlier than OTP.
- **Policy calibration (remaining 4.4).** Replace the other provisional constants with measured definitions: station entry/exit per station type, as equivalent meters plus fixed seconds (the starting values are in `docs/STATION-ACCESS-ASSUMPTIONS.md`), `minimumTransferSeconds` (30 s; to become the comfortable threshold that only marks a connection as rushed, while the 10 s rush minimum is the enforced limit), `defaultSameStopReboardSeconds` (60 s, which should know when one GTFS stop spans several platforms or levels), `defaultInStationTransferSeconds` (120 s), and the 500 m / 800 m street-transfer limits. Check them against MTA published times and the goldens. Decide whether sprint may shorten GTFS-derived transfer edges, and by how much; for station entry/exit it is decided: the distance part is sprintable, the fixed part is not.
- **4.5 Performance: done 2026-11-27.** Budget: **p95 < 300 ms per time-only door-to-door request** (search plus walk routing, excluding HTTP). Phases 5 and 6 are held to it.
  - **Benchmark.** `RealLatencyBenchmarkIT` (`mvn verify -Preal-latency`) runs a fixed, seeded sample of 200 trips (plus 20 warm-up) on the frozen snapshot with production settings: random station pairs at least 2 km apart, each endpoint moved 100–600 m from its station, random departures 06:00–22:00 on Thursday 2026-08-13, 1.33 m/s, 6 rounds.
  - **Target pruning.** A ride or walk that already arrives no earlier than the best destination arrival found so far is not extended. Time never goes backwards along a journey, so this cannot change an answer. The benchmark checks this on every run: it plans each trip with and without pruning and fails if any itinerary differs (0 of 200 differ). The 32 goldens are unchanged.
  - **Measured on the frozen snapshot (one laptop, JVM warm):**

    | | total p50 | total p95 | total max | search p50 | search p95 | walk routing p50 / p95 |
    |---|---|---|---|---|---|---|
    | Before pruning | 59 ms | 79 ms | 96 ms | 56 ms | 75 ms | 2 / 7 ms |
    | With pruning | 44 ms | 69 ms | 89 ms | 39 ms | 65 ms | 2 / 9 ms |

  - **Not done, on purpose: batching walks with a GraphHopper shortest-path tree.** Walk routing is about 2 ms of a 44 ms request; the search is the cost. Revisit only if Phase 5–6 walks get more expensive (for example many more access candidates).
  - **Unreachable trips in the sample (23 of 200).** 22 have no access or egress stop at all: mostly Staten Island and eastern Suffolk endpoints outside the OSM clip box (the 4.2 coverage gap), plus a few random endpoints that landed in parks or water. The other one ends near Pinelawn, an LIRR station with very little weekday service, and has no transit answer within 6 rounds. None is a routing bug.
  - Startup (5.5 s, mostly loading the MTA GTFS) is not part of the budget.
- **4.2 Snap report: done 2026-11-26.** At startup SprintWise measures how far each served station's coordinate is from the walkable street graph, logs a summary and a warning per station beyond `snapWarningMeters` (50 m), and serves the list at `GET /debug/stations/snap-report` (`?all=true` for every station).

  On the frozen snapshot: 622 stations; median 1.3 m; 95th percentile 28 m; 28 beyond 50 m, of which **22 are unsnappable**.
  - **OSM coverage gap (needs a decision).** The 22 unsnappable stations are the whole Staten Island Railway from Tottenville to Tompkinsville (21) and LIRR Southold and Greenport. The frozen OSM extract was clipped to `-74.05,40.50,-71.85,41.05` (`data/manifest.yml`): Staten Island is west of −74.05 and the North Fork is north of 41.05. St George (158 m) sits at the edge. Trips that start, end, or walk there cannot be planned with street walking. Fixing this means widening the clip box, which changes the frozen OSM snapshot and its GraphHopper cache, so it is a deliberate data change (golden re-review), not a code fix.
  - The other six are 50–68 m off the graph: E 180 St, 8 Av (N), Gun Hill Rd, Prospect Park, Elmont-UBS Arena, and St George. Station placement mid-block is what 4.3 entrances address.
  - **Not detectable this way:** a point close to *a* street but on the wrong side of tracks (Woodmere LIRR, about 100 m extra in PER-04). That is 4.3 work.

**Done when:** the enlarged golden suite passes all four checks, the latency budget is measured and met, the provisional constants have measured replacements, and every station walk starts or ends at an entrance or a logged fallback.

**Defer:** multiple itineraries, sprint.

### Phase 5: multi-criteria McRAPTOR (time-only criteria)

**Goal:** several meaningful itineraries rather than one earliest arrival.

**Build:**

- Replace the single best label per stop and kind with **bags** over `(arrival, boardings, walkSeconds)`. Earliest arrival stays a special case and must match Phase 4 exactly.
- Optional range RAPTOR (rRAPTOR) over a departure window, for "leave at 08:05 or 08:12" choices.
- Response: a small Pareto set, deduplicated by route sequence.

**Done when:** golden queries return 2–4 distinct sensible itineraries, the earliest-arrival member equals Phase 4's answer, and latency stays within budget.

**Defer:** sprint.

### Phase 6: sprint dimension in search

**Goal:** the minimum-sprint-to-catch model above.

**Build:**

- Add `sprintUsedSec` to labels, and `vSprint` and `maxSprintSecondsPerTrip` to requests.
- On boarding from on-foot labels, generate partial-sprint candidates for earlier departures within budget (formula above). Apply the same rule to access walks (from the origin) and transfer walks.
- Pareto dominance over `(arrival, sprintUsed)` within each `(stop, round, kind)` bag, documented in code exactly as in this file.
- Enable the synthetic sprint goldens (SYN-02, SYN-03, SYN-05 dominance) and add partial-sprint cases (for example, sprint 30 s of a 4-minute walk).
- **Sprinting through stations.** The partial-sprint rule applies to the station-access distance as well as the street distance, never to the fixed part (`T − f` moving time; see "Station entry/exit").
- **Rushed connections.** Switch the router's limit for a change of vehicle to the rush time (10 s) and mark each connection that uses less than the comfortable 30 s as rushed. This is one search with no second option kept (see "Rushed connections"). Add a synthetic case where a 10 s cross-platform change saves a whole headway; Queensboro Plaza (NYC-19) is the real case.

**Done when:** near-miss goldens find earlier trains with sprint that walking alone cannot; queries where sprint should not matter give equal best sprint and no-sprint arrivals; budget spent before a ride is never restored; and latency is within a separately stated sprint budget.

**Defer:** recharge, payoff policy, UX.

### Phase 7: sprint payoff policy and engine baseline

**Goal:** recommend sprints only when they really pay. Report the no-sprint plan as the baseline.

**Build:**

- `bestNoSprint` (this is `T₀`) and `bestAny` from the same search.
- Config: `minSprintPayoffMinutes`, `maxSprintSecondsPerTrip`.
- A counterfactual replay that strips sprints which do not change the boarded trip.
- Sprint segments of the form "sprint N s from X, starting at t".
- A list of rushed points in the response, with rider warnings ("Rush: cross the platform at Queensboro Plaza"). Rushes are not subject to the payoff rule; they are reported, not filtered.
- Response: `{ plan, baseline, savingsSeconds, sprintSegments[] }`.

**Done when:** small savings (SYN-04: a 2-minute egress gain) give no sprint advice; catch-an-earlier-train cases do, with annotated segments; and the baseline is never later than the plan.

### Phase 8: reliability margins and live data

**Goal:** sprint advice that holds up in the real system.

**Build:**

- Per-station or per-mode platform access buffers, and a minimum catch margin for sprint advice.
- Live-data context for rushed points: use real-time data to say how risky each rush is ("your connecting 7 is running 1 min late"). This changes the warning text only.
- GTFS-Realtime trip updates for MTA subway and LIRR. Delays and cancellations are applied to an overlay on the immutable timetable, keeping the snapshot for tests and goldens.
- A replay harness: record real-time snapshots and assert advice stays sane under them.

**Done when:** sprint advice is suppressed below the margin, live delays change answers where they should, and every golden runs both with and without real time.

### Phase 9: product API and minimal frontend

**Goal:** an end-to-end demo.

**Build:**

- `POST /plan` with a stable versioned contract: origin, destination, `departAt`, `walkSpeed`, sprint preferences. The `/debug/*` endpoints remain for inspection.
- A minimal frontend: pin or search, a results list, sprint badges, the baseline comparison, and a map with GraphHopper geometries (`includeGeometry` already exists on `/debug/plan`).
- Geocoding through an external service is a privacy decision. Do not send user locations anywhere without an explicit choice.

**Done when:** golden queries run from the browser, with SprintWise and the baseline side by side.

### Phase 10: operations

**Build:**

- CI runs the synthetic suite on every push. The NYC goldens run on a cached GraphHopper graph artifact.
- Structured logging: rounds, bag sizes, snap warnings, phase timings.
- A deliberate data refresh workflow: download → rebuild caches → rerun goldens → review diffs → bump the snapshot version.
- Deployment sizing (measure heap with both feeds plus GraphHopper; the current tests use 8 GB to be safe).
- **Coverage expansion.** MTA buses are not in the snapshot. The README promises bus stops, and bus feeds are roughly 10× the subway's stop-time volume, so treat them as a performance project with their own goldens.

### Phase 11: city portability (fork and plug in another city)

**Goal:** the portability goal above. A fork for another city changes data, config, and golden files only.

**What is New York specific today (to remove):**

- **Feed IDs in code.** `StationAccess` gives every station in the feed named `lirr` the LIRR open-air type, and treats the feed named `mta` as the one the MTA Subway Stations dataset joins to.
- **A city-specific station dataset.** The MTA "Subway Stations" CSV, with its own columns (`GTFS Stop ID`, `Structure`) and values (`Elevated`, `Open Cut`, ...), is read directly by `StationAccess`.
- **Station type names and values.** `StationType` (`LIRR_PENN`, `SUBWAY_DEEP`, ...) are New York categories with New York times.
- **The data snapshot.** `scripts/download-data.sh`, the OSM clip box in `data/manifest.yml`, and the default paths in `application.yml` all point to New York.
- **Tests.** The goldens, OTP baselines, and the latency benchmark (New York time zone, dates, feed names) are New York only.

**Build:**

- **Feeds and their defaults in config.** Each feed is listed in config with its ID, path, and a default station type (for example `lirr: { path: ..., defaultStationType: OPEN_AIR_RAIL }`). No Java code mentions `mta` or `lirr`.
- **One generic station-details file.** A documented CSV, for example `feed,stop_id,station_type,reason`, is the only station-details input the engine reads. Station types become a generic set (open-air, elevated, normal underground, deep, elevator-dependent, terminal, ...), each with its distance and fixed seconds in config, so a city can change the times without code changes.
- **Converters live outside the engine.** The MTA dataset reader becomes a converter script that writes the generic file. Another city writes its own converter, or fills the file in by hand. With no file, every station uses the feed's default type.
- **A documented input contract** (`docs/CITY-DATA.md`), the "cleaned" form a fork must produce:
  - GTFS requirements: parent stations for multi-platform stations; `transfers.txt` optional (the defaults apply without it); calendar and calendar dates; the features SprintWise does not support yet, such as frequency-based trips (check and list them).
  - OSM: one extract covering every station plus a walking margin. Entrance tags are used when present.
  - The station-details CSV format and the station types.
- **Data validation report at startup.** It lists stations without a parent station, stations not on the street graph (the 4.2 snap report), stations without entrances, stations without a type, and unsupported GTFS features. A fork sees what still needs cleaning before trusting any answer.
- **City-neutral tests.** The golden test harness reads its cases, time zone, and expected results from files. The latency benchmark takes its date and time zone from config. A fork adds a golden folder for its city; the New York goldens stay as the reference city.
- **A second-city trial.** Fork for one other city with public GTFS and OSM (for example a single-agency city). Write down every step that still needed code. The phase is done when that list is empty.

**Done when:** a fork can run another city by changing only data, config, and golden files; the input contract is documented; the startup report shows what is missing; and the second-city trial needed no Java changes.

**Defer:** multi-city in one running instance; automatic station-type inference from OSM (a possible later converter).

**Why one city (metro area) per instance, not the whole country:** memory is part of it. New York alone (two feeds plus GraphHopper) is run with an 8 GB heap, and a nationwide street graph and timetable would need far more. The bigger reason is trust: each city's data needs its own cleaning and its own golden trips before its answers can be believed, and almost no trip uses two cities' local transit, so one big instance adds cost without better answers. Each city runs as its own fork or deployment.

---

## Phase dependency graph

```
Phase 0-3 (done: data, GTFS index, RAPTOR, door-to-door time-only)
    |
    v
Phase 4 (realism + performance, reviewed goldens)
    |
    v
Phase 5 (McRAPTOR bags, time-only criteria)
    |
    v
Phase 6 (partial-sprint criterion)
    |
    v
Phase 7 (payoff policy + engine baseline T0)
    |
    +-------------------------+
    v                         v
Phase 8 (reliability + RT)   Phase 9 (API + frontend; may start once 7 lands)
    |                         |
    +------------+------------+
                 v
          Phase 10 (operations, coverage)

Phase 11 (city portability) can run any time after Phase 4, in parallel with 5-10.
```

User-facing sprint advice ships only after Phase 8.

---

## How to work with AI on this

**Do:**

- One phase per session; paste the phase section from this doc as the spec.
- Require tests and debug endpoints before closing a phase.
- Keep golden query IDs stable, and review every golden diff explicitly.
- Run the real-data profiles (`mvn verify -P<profile>`) for any change that touches scanning or routing.

**Don't:**

- Ask for the full router, frontend, and live data in one shot.
- Use OTP walk times or OTP itineraries at runtime.
- Prune the search against any external baseline.
- Add sprint before Phase 4's reviewed time-only goldens pass both ways.

**Example session opener (Phase 4):**

> Implement Phase 4 from `docs/ROUTING-PLAN.md`: add reviewed SprintWise expectations for the NYC goldens (asserted both ways), snap station access to OSM entrances, add target pruning and a GraphHopper shortest-path-tree access search, and measure p50/p95 over 200 sampled OD pairs. No McRAPTOR, no sprint.

---

## Configuration knobs

Implemented ones are under `sprintwise.walking.*` in `application.yml` / `WalkingProperties`.

| Key | Default | Status | Purpose |
|-----|---------|--------|---------|
| `enabled` | `true` | Implemented | Load GraphHopper; when off, coordinate requests return 503 |
| `osmPath` / `graphCachePath` | `../data/nyc-metro.osm.pbf` / `../data/graphhopper-foot` | Implemented | Frozen OSM input and derived graph cache |
| `defaultSpeedMetersPerSecond` | 1.33 | Implemented | Default `vWalk`; per-request override |
| `maxAccessMeters` / `maxAccessPathMeters` | 1000 / 1600 | Implemented | Access candidates (straight line) and routed limit |
| `maxEgressMeters` / `maxEgressPathMeters` | 1000 / 1600 | Implemented | Egress candidates and routed limit |
| `maxTransferMeters` / `maxTransferPathMeters` | 500 / 800 | Implemented | Street-transfer station pairs |
| `maxDirectWalkMeters` | 3000 | Implemented | Offer a walk-only itinerary |
| `gtfsReferenceSpeedMetersPerSecond` | 1.33 | Implemented | Converts GTFS transfer seconds to meters |
| `defaultInStationTransferSeconds` | 120 | Implemented | Platform change with no GTFS rule |
| `defaultSameStopReboardSeconds` | 60 | Implemented | Same-platform reboarding with no GTFS rule |
| `useStationTypes` / `mtaStationsPath` | `true` / `../data/mta-stations/mta-subway-stations.csv` | Implemented | Per-station entry/exit by type (MTA dataset + LIRR default + overrides) |
| `stationEntryExitMeters` / `stationEntryExitFixedSeconds` | 66.5 / 10 | Implemented (default for untyped stations) | Station entry/exit per station end: equivalent distance (scales with speed, sprintable) plus fixed time (fare gate, elevators) |
| `minimumTransferSeconds` | 30 | Implemented, provisional | Floor on every non-timed change of vehicle (becomes the comfortable threshold that marks a rush) |
| `rushTransferSeconds` | 10 (planned) | Phase 6–8 | Enforced minimum per change of vehicle; below `minimumTransferSeconds` the connection is marked as rushed |
| `useStationEntrances` / `entranceCachePath` | `true` / `../data/station-entrances.csv` | Implemented | Route walks via OSM station entrances; derived cache |
| `maxEntranceDistanceMeters` / `entranceTieMarginMeters` | 150 / 0 | Implemented | Entrance → nearest station matching (margin 0 = nearest only) |
| `entrancesRoutedPerStation` | 3 | Implemented | Entrances routed per station for access/egress |
| `snapWarningMeters` | 50 | Implemented | Snap-distance warnings |
| `maxRounds` | 4 (`/debug/raptor`), 6 (`/debug/plan`), max 8 | Implemented | Boarding cap |
| `vSprint` / `maxSprintSecondsPerTrip` | | Phase 6 | Sprint speed and budget |
| `minSprintPayoffMinutes` | | Phase 7 | Minimum saving to recommend a sprint |
| `platformAccessBufferSeconds` / `minCatchMarginSeconds` | | Phase 8 | Reliability margins |

---

## Success criteria (project-level)

- A user sets a walk speed; GraphHopper supplies every pedestrian path and SprintWise applies that speed to every walk, including published transfers. *(Done for walking.)*
- Every golden query routes door to door with a reviewed, plausible itinerary. *(Routes today; reviewed expectations come in Phase 4.)*
- The engine finds trips where a short, **partial** sprint catches a materially earlier train.
- Sprint budget is measured in real sprint seconds and never recharges within a journey.
- Sprint advice is suppressed when savings are below `minSprintPayoffMinutes` or the catch margin is unsafe.
- The baseline `T₀` is the engine's own no-sprint plan on the same map, speed, and transfer rules.
- Golden queries pass regression after every phase merge.
- A fork can run SprintWise for another city by replacing data, config, and golden files only (Phase 11).
