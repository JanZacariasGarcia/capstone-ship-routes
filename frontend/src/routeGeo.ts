import type { FeatureCollection, LineString, Point } from "geojson"
import type { Route } from "./api"

const DAY_MS = 86_400_000

function dayNumber(iso: string) {
  return Math.round(Date.parse(iso.slice(0, 10) + "T00:00:00Z") / DAY_MS)
}

/** Shift each longitude by whole turns so the line never jumps across the antimeridian. */
export function unwrap(lons: number[]): number[] {
  const out: number[] = []
  for (const lon of lons) {
    if (out.length === 0) {
      out.push(lon)
      continue
    }
    const prev = out[out.length - 1]
    let l = lon
    while (l - prev > 180) l -= 360
    while (l - prev < -180) l += 360
    out.push(l)
  }
  return out
}

/** Position of a date within the route, 0 at the first day and 1 at the last. */
export function dateFraction(route: Pick<Route, "from" | "to">, iso: string) {
  const a = dayNumber(route.from)
  const b = dayNumber(route.to)
  return b === a ? 1 : Math.min(1, Math.max(0, (dayNumber(iso) - a) / (b - a)))
}

export type RouteGeo = {
  /** One segment per pair of consecutive located days; `missing` when days lie between them. */
  segments: FeatureCollection<LineString, { t: number; missing: boolean; from: string; to: string }>
  points: FeatureCollection<Point, { t: number; date: string; hours: number; speedKn: number; accuracyDeg: number }>
  gaps: FeatureCollection<LineString, { start: string; end: string; hours: number; distanceKm: number | null; intentional: boolean | null }>
  loitering: FeatureCollection<Point, { start: string; end: string; hours: number; avgSpeedKn: number }>
  bounds: [[number, number], [number, number]] | null
}

export function routeGeo(route: Route): RouteGeo {
  const pts = route.points
  const lons = unwrap(pts.map((p) => p.lon))
  const coords = pts.map((p, i) => [lons[i], p.lat] as [number, number])

  const segments: RouteGeo["segments"] = { type: "FeatureCollection", features: [] }
  for (let i = 1; i < pts.length; i++) {
    const gapDays = dayNumber(pts[i].date) - dayNumber(pts[i - 1].date)
    segments.features.push({
      type: "Feature",
      properties: {
        t: dateFraction(route, pts[i].date),
        missing: gapDays > 1,
        from: pts[i - 1].date,
        to: pts[i].date,
      },
      geometry: { type: "LineString", coordinates: [coords[i - 1], coords[i]] },
    })
  }

  const points: RouteGeo["points"] = {
    type: "FeatureCollection",
    features: pts.map((p, i) => ({
      type: "Feature",
      properties: { t: dateFraction(route, p.date), date: p.date, hours: p.hours, speedKn: p.speedKn, accuracyDeg: p.accuracyDeg },
      geometry: { type: "Point", coordinates: coords[i] },
    })),
  }

  const gaps: RouteGeo["gaps"] = {
    type: "FeatureCollection",
    features: route.gaps.map((g) => {
      const [a, b] = unwrap([g.offLon, g.onLon])
      return {
        type: "Feature",
        properties: { start: g.start, end: g.end, hours: g.hours, distanceKm: g.distanceKm, intentional: g.intentional },
        geometry: { type: "LineString", coordinates: [[a, g.offLat], [b, g.onLat]] },
      }
    }),
  }

  const loitering: RouteGeo["loitering"] = {
    type: "FeatureCollection",
    features: route.loitering.map((l) => ({
      type: "Feature",
      properties: { start: l.start, end: l.end, hours: l.hours, avgSpeedKn: l.avgSpeedKn },
      geometry: { type: "Point", coordinates: [l.lon, l.lat] },
    })),
  }

  const all: [number, number][] = [
    ...coords,
    ...route.portCalls.map((c) => [c.lon, c.lat] as [number, number]),
  ]
  let bounds: RouteGeo["bounds"] = null
  if (all.length > 0) {
    const ref = coords.length ? coords[0][0] : all[0][0]
    const xs = unwrap([ref, ...all.map((c) => c[0])]).slice(1)
    const ys = all.map((c) => c[1])
    bounds = [
      [Math.min(...xs), Math.min(...ys)],
      [Math.max(...xs), Math.max(...ys)],
    ]
  }
  return { segments, points, gaps, loitering, bounds }
}
