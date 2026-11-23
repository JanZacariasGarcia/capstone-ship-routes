import { describe, expect, it } from "vitest"
import type { Route } from "./api"
import { dateFraction, routeGeo, unwrap } from "./routeGeo"

describe("unwrap", () => {
  it("keeps a line continuous across the antimeridian", () => {
    expect(unwrap([170, 179, -179, -170])).toEqual([170, 179, 181, 190])
    expect(unwrap([-170, 175])).toEqual([-170, -185])
  })
})

describe("dateFraction", () => {
  it("maps the first day to 0 and the last to 1", () => {
    const r = { from: "2023-08-04", to: "2023-08-28" }
    expect(dateFraction(r, "2023-08-04")).toBe(0)
    expect(dateFraction(r, "2023-08-28")).toBe(1)
    expect(dateFraction(r, "2023-08-16")).toBeCloseTo(0.5)
  })
})

describe("routeGeo", () => {
  const route = {
    vesselId: "x",
    vesselName: null,
    from: "2023-08-01",
    to: "2023-08-05",
    accuracyDeg: 10,
    method: "",
    points: [
      { date: "2023-08-01", lon: 105, lat: 0, hours: 24, speedKn: 10, accuracyDeg: 10, tiles: [] },
      { date: "2023-08-02", lon: 95, lat: 0, hours: 24, speedKn: 18, accuracyDeg: 10, tiles: [] },
      { date: "2023-08-05", lon: 75, lat: 10, hours: 24, speedKn: 18, accuracyDeg: 10, tiles: [] },
    ],
    missingDays: ["2023-08-03", "2023-08-04"],
    portCalls: [],
    gaps: [],
    loitering: [],
    legs: [],
    voyages: [],
    stats: { tileChecks: 0, gfwCalls: 0, cacheHits: 0, seconds: 0 },
    builtAt: "",
  } satisfies Route

  it("marks segments that skip days as missing", () => {
    const g = routeGeo(route)
    expect(g.segments.features.map((f) => f.properties.missing)).toEqual([false, true])
  })

  it("bounds every point", () => {
    expect(routeGeo(route).bounds).toEqual([
      [75, 0],
      [105, 10],
    ])
  })
})
