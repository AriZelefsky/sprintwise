# Station access assumptions

How long SprintWise assumes it takes to get from the street to a platform, or from a platform to the street, at **one station end**. These numbers are assumptions, not measurements. Phase 4.4 replaces them where better data exists, and the owner's real-life personal trips are the main check on them.

## The model

Every station end is split into two parts:

- **Distance part.** Stairs, passageways, and escalators. Its time depends on how fast you move. It is stored as an equivalent ("phony") walking distance at the reference speed of **1.33 m/s**: `equivalent meters = seconds × 1.33`. A faster walker gets through it faster, and Phase 6 sprinting may shorten it like any other walk, using sprint budget. **Escalators count here**, because you can walk or run up them.
- **Fixed part.** Time that no amount of hurrying shortens: tapping through the fare gate, and waiting for and riding an elevator. **Elevators count here.**

A walk's time is `(street meters + station equivalent meters) ÷ your speed + fixed seconds`. An access or egress walk has one station end. A street transfer between two stations has two (leave one, enter the other). Changes inside one station (platform changes, MTA published transfers) are not station ends; they use their own transfer times.

Entry and exit are assumed equal for now. Entry is a little longer in reality because of fare gates; they can be split later if the personal trips show it matters.

## Assumed values per station type

All times are per station end at 1.33 m/s.

| Station type | Examples | Distance part | Equivalent meters | Fixed part | Total at 1.33 m/s |
|---|---|---|---|---|---|
| LIRR, open-air platform at street level | Woodmere, Hewlett, most suburban stations | 15 s | 20 m | 0 s (no fare gates) | **15 s** |
| LIRR, elevated or embankment | Jamaica, Woodside, Valley Stream | 45 s | 60 m | 0 s | **45 s** |
| LIRR, underground terminal (shallow) | Atlantic Terminal | 60 s | 80 m | 0 s | **60 s** |
| LIRR, Penn Station | Penn Station | 120 s | 160 m | 0 s | **120 s** |
| LIRR, very deep (long escalators) | Grand Central Madison | 240 s | 319 m | 0 s | **240 s** |
| Subway, at grade or open cut | Some Brooklyn and Rockaway stations | 20 s | 27 m | 10 s (fare gate) | **30 s** |
| Subway, elevated | The 7 in Queens; the 1 north of Dyckman St; J/Z | 35 s | 47 m | 10 s | **45 s** |
| Subway, normal underground (one level down) | Most Manhattan and Brooklyn stations | 50 s | 66.5 m | 10 s | **60 s** |
| Subway, deep with stairs or escalators (two or more levels) | South Ferry (1), 34 St–Hudson Yards, Lexington Av–63 St, Roosevelt Island | 120 s | 160 m | 10 s | **130 s** |
| Subway, deep and elevator-dependent | 181 St (1), 191 St (1), 190 St (A), 168 St (1) | 30 s (corridors) | 40 m | 100 s (10 s gate + about 60 s average elevator wait + 30 s ride) | **130 s** |

What each part covers:

- **Distance part:** walking from the entrance through the station, stairs up or down, escalators, and the mezzanine to the platform (or the reverse).
- **Fixed part:** the fare gate (subway only; the LIRR has no fare gates) and, where needed, the elevator wait and ride.

## What is implemented today

- **Every station has a type (since 2026-11-27).**
  - **Subway:** from the MTA open-data "Subway Stations" dataset (data.ny.gov `39hk-dx4f`), frozen in `data/mta-stations/mta-subway-stations.csv`. All 496 stations join on the GTFS parent stop ID. Mapping: `Subway` → normal underground; `Elevated`, `Viaduct`, `Embankment` → elevated; `At Grade`, `Open Cut` → at grade.
  - **LIRR:** open-air by default.
  - **Overrides:** a hand-checked list in `backend/src/main/resources/station-type-overrides.csv`, one reason per line, covers deep stations (South Ferry, 34 St–Hudson Yards, Lexington Av/63 St, Roosevelt Island), elevator-dependent stations (181 St, 191 St and 168 St on the 1, and 190 St on the A), and the LIRR's Penn, Grand Central Madison, Atlantic Terminal, Jamaica, Woodside, and Valley Stream.
  - **On the frozen snapshot:** 275 underground, 163 elevated, 50 at grade, and 4 deep subway stations, plus 4 elevator-dependent ones; 120 open-air, 3 elevated, and 3 terminal LIRR stations.
  - Feeds with no type source (test feeds) use the configured default of 66.5 m plus 10 s.
- **The split already works.** The distance part scales with the requester's walking speed; the fixed part does not. In the debug JSON, walk legs show `stationEquivalentMeters` and `stationFixedSeconds`, and `distanceMeters` remains the real street distance.
- **Sprinting is not implemented yet (Phase 6).** When it is, it may shorten the distance part only, at sprint speed and against the sprint budget, and never the fixed part.

## Open questions for real-life checking

- **Grand Central Madison (240 s per end)** makes PER-08 (Gourmet Glatt → PwC) 72 s later than OTP's cautious run, so PER-08 is a known failure. The value has not been tuned to pass the test. The owner's real-life platform-to-street time there should set it.
- **181 St on the A** is deep but not in the override list; it is typed as normal underground.
- The **elevated LIRR list** (Jamaica, Woodside, Valley Stream) is partial. Other elevated or embankment stations are still open-air.

## Known simplifications

- Climbing stairs is slower than walking on the flat, even when running. The equivalent distance is in flat-walking terms; Phase 6 may add a stair factor when sprinting.
- Elevator waits vary widely. The 60 s average is a placeholder.
- Escalators that are out of service, crowding, and closed entrances are not modeled.
- One value per station type. Individual deep stations should get their own values in Phase 4.4.
