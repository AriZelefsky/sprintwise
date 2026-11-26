# sprintwise
SprintWise is a multimodal trip planner built around a simple idea: transit directions should account for how fast you actually walk, and that sometimes running for a quick minute can save you a whole lot more than a minute.

Most mapping apps assume everyone walks at roughly the same pace. SprintWise lets you choose your actual walking speed, then uses it to find routes across walking and public transit that better match how you really move.

But the fun part is what happens when a route is almost possible. SprintWise can recognize when a short sprint to a station, bus stop, or transfer point could get you onto a much earlier train or bus. If running for 60 or 90 seconds can shave several minutes off the trip, it will tell you.

The goal is not to make every route a workout. SprintWise specifically looks for the moments where a little extra effort has an outsized payoff.

Maybe the normal route has you walking to the subway, missing a train by a minute, and waiting eight minutes for the next one. SprintWise might instead tell you to pick up the pace for a few blocks, catch the first train, and get to your destination noticeably sooner.

Under the hood, we built the routing engine largely from scratch. Transit is searched with our own round-based RAPTOR engine over GTFS timetables, while an embedded GraphHopper street graph supplies every walking path: to the station, between platforms and lines, and to the door. We extend the search into a multi-criteria, resource-constrained one, so the algorithm can reason about walking at different speeds, limited amounts of sprinting, scheduled departures, and whether spending some of that sprint time now unlocks a significantly faster route later. GTFS and GTFS-Realtime data supply the transit network, schedules, and live updates, while our own routing logic determines how to actually get from point A to point B.

Ever got stuck waiting 59 minutes for the next train, wishing Google Maps would have just told you to sprint to catch the train that departed moments ago? SprintWise is there for you.


## Setup 

### 0. Prerequisites
- JDK 25 and Maven (backend and OTP; use Java 25 consistently rather than a different major version)
- Node.js and npm (frontend)
- `curl`, `unzip`, and `osmium-tool` (used by the data download script; install osmium with `brew install osmium-tool`)

### 1. Clone the repo
```bash
git clone https://github.com/AriZelefsky/sprintwise.git
cd sprintwise
```

### 2. Download map and transit data
```bash
./scripts/download-data.sh
```
This downloads the NY state OpenStreetMap extract temporarily, clips it to the NYC + Long Island metro area, and saves it as `data/nyc-metro.osm.pbf`. It also downloads MTA subway and LIRR GTFS feeds into `data/gtfs/`. See `data/README.md` for details on what's included.

### 3. Backend setup

On macOS with Homebrew, install and select the pinned JDK for the current shell:

```bash
brew install openjdk@25
export JAVA_HOME="$(brew --prefix openjdk@25)"
export PATH="$JAVA_HOME/bin:$PATH"
```

Confirm that both the shell and Maven are using Java 25:

```bash
java --version
mvn --version
```

Both commands must report Java 25. The repository's `.java-version`, Maven compiler target, and Maven Enforcer rule all pin this requirement.

```bash
cd backend
mvn install
```

Run the normal synthetic/unit suite with `mvn test`. To also build and measure the
complete frozen MTA timetable index in a separate Java process capped at 2 GiB,
run `mvn verify -Preal-mta-index`. The optional integration test skips itself when
`data/gtfs/mta/` is unavailable.

Start the backend from `backend/` with:

```bash
mvn spring-boot:run
```

It reads the frozen MTA and LIRR feeds from `../data/gtfs/`, loads the GraphHopper
foot graph from `../data/graphhopper-foot/`, and listens on port 8081, leaving
OTP's port 8080 free. The **first** start imports `../data/nyc-metro.osm.pbf` into
that graph cache (about 10 seconds); later starts load it in under a second. Delete
the cache folder to force a rebuild. Override settings without changing the
snapshot with `SPRINTWISE_MTA_GTFS_PATH`, `SPRINTWISE_LIRR_GTFS_PATH`,
`SPRINTWISE_OSM_PATH`, `SPRINTWISE_GRAPH_CACHE_PATH`,
`SPRINTWISE_WALKING_ENABLED=false` (skip GraphHopper; coordinate requests then
return 503), and `SERVER_PORT`. Relative paths resolve against the directory you
start from.

Door-to-door, time-only planning (coordinates, stops such as `mta:127S`, or
parent stations such as `mta:127`; the walking speed is in meters per second):

```bash
curl -s -X POST http://localhost:8081/debug/plan -H 'Content-Type: application/json' -d '{
  "from": {"lat": 40.889248, "lon": -73.898583},
  "to":   {"lat": 40.755290, "lon": -73.987495},
  "departAt": "2026-08-13T08:00:00-04:00",
  "walkSpeedMetersPerSecond": 1.33
}'
```

Exact-stop routing (transit plus transfer walks) and timetable inspection (all IDs
are `feed:id`; timestamps must include an explicit UTC offset):

```bash
curl -s -X POST http://localhost:8081/debug/raptor -H 'Content-Type: application/json' \
  -d '{"fromStopId":"mta:101S","toStopId":"mta:127S","departAt":"2026-08-13T08:00:00-04:00"}'
curl 'http://localhost:8081/debug/stop/mta:101'
curl 'http://localhost:8081/debug/departures?stopId=mta:101S&at=2026-08-13T08:00:00-04:00&limit=3'
curl 'http://localhost:8081/debug/trip/mta:L0S1-1-1094-S02_048200_1..S15R'
curl 'http://localhost:8081/debug/services?feedId=mta&date=2026-08-13'
curl 'http://localhost:8081/debug/stations/snap-report'   # stations far from walkable streets
```

If a configured feed cannot be loaded, the application remains available for
diagnosis and its endpoints return a structured HTTP 503 error describing the
feed ID and source path.

The door-to-door golden queries (frozen NYC data, compared with OTP) run with
`mvn verify -Preal-door-to-door`; see `docs/golden-queries.md`.

### 4. Frontend setup
```bash
cd frontend
npm install
```

### 5. Build and run OTP
```bash
./scripts/run-otp.sh      # one-time graph build (re-run when data changes)
./scripts/start-otp.sh    # start routing server at http://localhost:8080
```
