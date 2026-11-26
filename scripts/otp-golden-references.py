#!/usr/bin/env python3
"""Regenerate the two OTP reference runs used to bracket the NYC golden queries.

Run this only deliberately, against the frozen graph, and review the diff before
committing (golden results are never regenerated as part of a normal test run):

    ./scripts/start-otp.sh          # in another terminal; serves data/graph.obj
    ./scripts/otp-golden-references.py

It reads the case list (origin, destination, departAt, optional
searchWindowSeconds) from backend/src/test/resources/golden/otp-real-baseline.json
and writes backend/src/test/resources/golden/otp-real-bands.json with, per case:

  cautious - OTP 2.9 stock preferences (2 min transfer slack added on top of GTFS
             transfer times, walk reluctance 2.0, 600 s board cost). SprintWise's
             no-sprint arrival must never be later than this.
  minimal  - OTP with every comfort penalty removed: 0 s slack, walk reluctance
             1.0, no board or transfer cost, wait reluctance 1.0. SprintWise may be
             earlier than this only by a small margin or a reviewed allowance.

For each profile the earliest-arriving itinerary OTP returns inside the search
window is recorded (ties: fewer transfers). Only the Python standard library is
used.
"""
import datetime
import json
import pathlib
import sys
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
CASES = ROOT / "backend/src/test/resources/golden/otp-real-baseline.json"
OUTPUT = ROOT / "backend/src/test/resources/golden/otp-real-bands.json"
OTP_URL = "http://localhost:8080/otp/gtfs/v1"
WALK_SPEED = 1.33
DEFAULT_WINDOW_SECONDS = 3600

PROFILES = {
    "cautious": None,
    "minimal": {
        "street": {"walk": {"speed": WALK_SPEED, "reluctance": 1.0, "boardCost": 0}},
        "transit": {
            "transfer": {"slack": "PT0S", "cost": 0},
            "board": {"waitReluctance": 1.0},
        },
    },
}

QUERY = """
query($o: PlanLabeledLocationInput!, $d: PlanLabeledLocationInput!, $dt: OffsetDateTime!,
      $prefs: PlanPreferencesInput, $win: Duration) {
  planConnection(origin: $o, destination: $d, dateTime: {earliestDeparture: $dt},
                 first: 20, searchWindow: $win, preferences: $prefs) {
    routingErrors { code description }
    edges { node {
      start end numberOfTransfers
      legs { mode transitLeg route { shortName } from { stop { gtfsId } } to { stop { gtfsId } } }
    } }
  }
}
"""


def point(node):
    return {"location": {"coordinate": {"latitude": node["lat"], "longitude": node["lon"]}}}


def plan(case, preferences):
    window = case.get("searchWindowSeconds", DEFAULT_WINDOW_SECONDS)
    variables = {
        "o": point(case["origin"]),
        "d": point(case["destination"]),
        "dt": case["departAt"],
        "win": f"PT{window}S",
        "prefs": preferences,
    }
    body = json.dumps({"query": QUERY, "variables": variables}).encode()
    request = urllib.request.Request(OTP_URL, body, {"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=300) as response:
        data = json.load(response)
    if "errors" in data:
        raise RuntimeError(f"{case['id']}: {data['errors']}")
    return data["data"]["planConnection"]


def normalize(itinerary):
    legs = []
    for leg in itinerary["legs"]:
        if leg["transitLeg"]:
            legs.append(f"{leg['mode']}:{leg['route']['shortName']}" if leg["mode"] == "SUBWAY" else leg["mode"])
        else:
            legs.append(leg["mode"])
    return {
        "start": itinerary["start"],
        "end": itinerary["end"],
        "transfers": itinerary["numberOfTransfers"],
        "legs": legs,
    }


def earliest(plan_result, case_id, profile):
    itineraries = [edge["node"] for edge in plan_result["edges"]]
    if not itineraries:
        raise RuntimeError(f"{case_id}/{profile}: OTP returned no itinerary {plan_result['routingErrors']}")
    best = min(itineraries, key=lambda it: (datetime.datetime.fromisoformat(it["end"]), it["numberOfTransfers"]))
    result = normalize(best)
    result["itinerariesReturned"] = len(itineraries)
    return result


def main():
    cases = json.loads(CASES.read_text())["cases"]
    output = {
        "description": "Two OTP 2.9 reference runs bracketing SprintWise's no-sprint arrival "
                       "(see scripts/otp-golden-references.py and docs/golden-queries.md)",
        "otpVersion": "2.9.0",
        "timezone": "America/New_York",
        "generatedAt": datetime.date.today().isoformat(),
        "walkSpeedMetersPerSecond": WALK_SPEED,
        "profiles": {
            "cautious": "OTP stock preferences (no preferences sent)",
            "minimal": PROFILES["minimal"],
        },
        "cases": [],
    }
    for case in cases:
        entry = {"id": case["id"], "departAt": case["departAt"]}
        if "searchWindowSeconds" in case:
            entry["searchWindowSeconds"] = case["searchWindowSeconds"]
        for name, preferences in PROFILES.items():
            entry[name] = earliest(plan(case, preferences), case["id"], name)
        output["cases"].append(entry)
        print(f"{case['id']}: cautious {entry['cautious']['end'][11:19]} {entry['cautious']['legs']}  "
              f"minimal {entry['minimal']['end'][11:19]} {entry['minimal']['legs']}")
    OUTPUT.write_text(json.dumps(output, indent=2) + "\n")
    print(f"wrote {OUTPUT.relative_to(ROOT)}")


if __name__ == "__main__":
    try:
        main()
    except urllib.error.URLError as error:
        sys.exit(f"OTP is not reachable at {OTP_URL} ({error}); start it with ./scripts/start-otp.sh")
