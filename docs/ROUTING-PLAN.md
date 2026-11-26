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
| 4 | Realism and performance hardening of time-only search | Next |
| 5 | Multi-criteria McRAPTOR (several itineraries) | |
| 6 | Sprint dimension in search (partial sprints) | |
| 7 | Sprint payoff policy and no-sprint baseline from our own engine | |
| 8 | Reliability margins and GTFS-Realtime | |
| 9 | Product `/plan` API and minimal frontend | |
| 10 | Operations: CI goldens, data refresh, deployment | |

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

- `stationEntryExitSeconds` (60 s) adds fixed, speed-independent time for stairs and fare control at each station end of a street walk: once for access and egress, twice for a street transfer between stations. It is skipped when the endpoint is the station itself.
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

### Tight ("hustle") connections (Phases 6–8): planned

Today every non-timed change of vehicle needs at least `minimumTransferSeconds` (30 s), even a true cross-platform change where the next train is a few steps away (Queensboro Plaza N/W ↔ 7, which the MTA publishes as 0 s). That is safe but throws away exactly the kind of connection SprintWise exists to find. The plan:

- **Two thresholds instead of one floor.** A *comfortable* minimum (the current 30 s, recalibrated in Phase 4) and a lower *hustle* minimum, set by the physical move: cross-platform walking distance at sprint speed plus door time, for example 10 s. A connection between the two is allowed but tagged as a hustle connection. Below the hustle minimum it is impossible.
- **Keep both options.** A hustle connection is a separate search state, like a partial sprint (Phase 6). The search keeps the hustle option and the comfortable one; neither dominates the other.
- **Recommend it only when it pays (Phase 7).** Advise a hustle connection only if it saves at least the payoff threshold (typically a whole headway). Always show the fallback: "if you miss it, the next 7 is at 11:21."
- **Warn the rider.** Response legs carry a flag and wording such as "Tight connection: cross the platform quickly."
- **Risk-aware (Phase 8).** Advise a hustle connection only when live data (GTFS-Realtime) shows it is achievable, and say so plainly when it is a gamble.
- **Know when it really is cross-platform.** Today SprintWise can only infer this from MTA 0 s rules (59 pairs) or a shared GTFS stop, and a shared stop ID is not proof: 7 Av covers more than one level. A curated list of cross-platform pairs, or OSM platform mapping, is needed before hustle advice ships.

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
- Provisional realism settings: 60 s station entry/exit at each station end of a street walk, and a 30 s minimum on every non-timed change of vehicle.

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

- Station entry/exit (60 s) and the transfer floor (30 s) are provisional constants, not measured values.
- SprintWise uses the MTA's published transfer times with zero spare seconds (NYC-02). A reliability margin on top is Phase 8 policy.
- One GTFS stop ID can cover several platforms or levels (7 Av in NYC-03), and the 60 s same-stop change does not know that.
- Walks end at station coordinates, not entrances.
- Access and egress use one GraphHopper route per candidate coordinate rather than a one-to-many search.
- There is no target pruning.
- Only one itinerary is returned.

### Phase 4: realism and performance hardening (time-only)

**Goal:** make time-only answers trustworthy and fast *before* multiplying the label space with McRAPTOR and sprint. Every later phase inherits these numbers.

**Build:**

- **More golden cases.** The bracketing and reviewed-result scheme exists for the original 10 cases. Add 10–20 more: transfer-heavy, weekend, late night, airport/AirTrain-adjacent, and Penn/Atlantic/Jamaica cross-feed trips. Generate their OTP bands with `scripts/otp-golden-references.py` and review each one, writing any allowance's reason down.
- **Station entrances.** Snap access and egress to OSM `railway=subway_entrance` / `public_transport=entrance` nodes near each station instead of the station centroid. Assign each entrance to the stations it serves. Fall back to the centroid and log it.
- **Policy calibration.** Replace the provisional constants with measured definitions: `stationEntryExitSeconds` (60 s, ideally per station or entrance and by depth), `minimumTransferSeconds` (30 s; to become the comfortable threshold, with a separate hustle minimum for verified cross-platform pairs), `defaultSameStopReboardSeconds` (60 s, which should know when one GTFS stop spans several platforms or levels), `defaultInStationTransferSeconds` (120 s), and the 500 m / 800 m street-transfer limits. Check them against MTA published times and the goldens. Decide whether sprint may shorten GTFS-derived transfer edges and station entry/exit, and by how much.
- **Performance.**
  - Target pruning (stop expanding labels that cannot beat the best destination arrival).
  - Batch access and egress with a GraphHopper shortest-path tree (one Dijkstra per request).
  - Measure p50/p95 over a fixed sample of 200 random origin–destination pairs. Write the budget down (proposal: p95 < 300 ms time-only) so Phases 5–6 can be held to it.
- **Snap report.** Log at startup the station coordinates and entrances that snap more than 50 m from the walkable graph. Fix or override the worst.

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
- **Hustle connections.** Allow changes of vehicle between the hustle and comfortable minimums as separate tagged search states (see "Tight ('hustle') connections"). Add a synthetic case where a 10 s cross-platform change saves a whole headway.

**Done when:** near-miss goldens find earlier trains with sprint that walking alone cannot; queries where sprint should not matter give equal best sprint and no-sprint arrivals; budget spent before a ride is never restored; and latency is within a separately stated sprint budget.

**Defer:** recharge, payoff policy, UX.

### Phase 7: sprint payoff policy and engine baseline

**Goal:** recommend sprints only when they really pay. Report the no-sprint plan as the baseline.

**Build:**

- `bestNoSprint` (this is `T₀`) and `bestAny` from the same search.
- Config: `minSprintPayoffMinutes`, `maxSprintSecondsPerTrip`.
- A counterfactual replay that strips sprints which do not change the boarded trip.
- Sprint segments of the form "sprint N s from X, starting at t".
- Hustle-connection advice under the same payoff rule, with a rider warning and the fallback departure.
- Response: `{ plan, baseline, savingsSeconds, sprintSegments[] }`.

**Done when:** small savings (SYN-04: a 2-minute egress gain) give no sprint advice; catch-an-earlier-train cases do, with annotated segments; and the baseline is never later than the plan.

### Phase 8: reliability margins and live data

**Goal:** sprint advice that holds up in the real system.

**Build:**

- Per-station or per-mode platform access buffers, and a minimum catch margin for sprint advice.
- Risk gating for hustle connections: advise them only when real-time data shows they are achievable, with explicit "may not make it" wording otherwise.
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
| `stationEntryExitSeconds` | 60 | Implemented, provisional | Stairs and fare control at each station end of a street walk |
| `minimumTransferSeconds` | 30 | Implemented, provisional | Floor on every non-timed change of vehicle (becomes the comfortable threshold) |
| `hustleTransferSeconds` | | Phase 6–8 | Lower minimum for verified cross-platform changes, advised with a rider warning |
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
