// Types and calls for the Java API. The site never calls Global Fishing Watch directly.

export const API_URL: string = (import.meta.env.VITE_API_URL as string | undefined)?.replace(/\/+$/, "") || "http://localhost:8080"

export type Vessel = {
  id: string
  name: string | null
  flag: string | null
  type: string | null
  imo: string | null
  mmsi: string | null
  callsign: string | null
  lengthM: number | null
  firstSeen: string | null
  lastSeen: string | null
}

export type RoutePoint = {
  date: string
  lon: number
  lat: number
  hours: number
  speedKn: number
  accuracyDeg: number
  tiles: string[]
}

export type PortCall = {
  port: string | null
  anchorageId: string | null
  country: string | null
  lat: number
  lon: number
  arrival: string
  departure: string
  hoursInPort: number
  visits: number
  confidence: number
}

export type AisGap = {
  start: string
  end: string
  hours: number
  distanceKm: number | null
  offLat: number
  offLon: number
  onLat: number
  onLon: number
  intentional: boolean | null
}

export type Loitering = { start: string; end: string; lat: number; lon: number; hours: number; avgSpeedKn: number }

export type Leg = {
  fromPort: string | null
  fromCountry: string | null
  toPort: string | null
  toCountry: string | null
  departure: string
  arrival: string
  days: number
}

export type Voyage = Leg & {
  direction: string
  via: "SUEZ" | "CAPE" | "UNKNOWN"
  viaReason: string
  callsBetween: string[]
}

export type Route = {
  vesselId: string
  vesselName: string | null
  from: string
  to: string
  accuracyDeg: number
  method: string
  points: RoutePoint[]
  missingDays: string[]
  portCalls: PortCall[]
  gaps: AisGap[]
  loitering: Loitering[]
  legs: Leg[]
  voyages: Voyage[]
  stats: { tileChecks: number; gfwCalls: number; cacheHits: number; seconds: number }
  builtAt: string
}

export type RouteJob = {
  jobId: string
  status: "queued" | "running" | "done" | "failed"
  progress: { stage: string; tilesChecked: number; daysLocated: number; daysTotal: number }
  error: string | null
  route: Route | null
}

export class ApiError extends Error {}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  let res: Response
  try {
    res = await fetch(API_URL + path, init)
  } catch (e) {
    if (init?.signal?.aborted) throw e
    throw new ApiError(`Could not reach the server at ${API_URL}.`)
  }
  if (!res.ok) {
    let message = `The server answered ${res.status}.`
    try {
      const body = (await res.json()) as { error?: string }
      if (body.error) message = body.error
    } catch {
      /* not JSON */
    }
    throw new ApiError(message)
  }
  return (await res.json()) as T
}

export function health(signal?: AbortSignal): Promise<boolean> {
  return fetch(API_URL + "/api/health", { signal }).then(
    (r) => r.ok,
    () => false,
  )
}

export function searchVessels(q: string, signal?: AbortSignal): Promise<Vessel[]> {
  return request(`/api/vessels/search?q=${encodeURIComponent(q)}`, { signal })
}

export function getVessel(id: string, signal?: AbortSignal): Promise<Vessel> {
  return request(`/api/vessels/${encodeURIComponent(id)}`, { signal })
}

export function startRoute(body: { vesselId: string; from: string; to: string; accuracyDeg: number }): Promise<RouteJob> {
  return request("/api/routes", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
  })
}

export function getRouteJob(jobId: string, signal?: AbortSignal): Promise<RouteJob> {
  return request(`/api/routes/${encodeURIComponent(jobId)}`, { signal })
}

// ------------------------------------------------------------------ ports

export type PortSummary = {
  id: string
  name: string
  country: string
  bbox: [number, number, number, number]
  hasPortVisits: boolean
  note: string
  events: { date: string; label: string }[]
}

export type PortMonth = {
  month: string
  arrivals: number | null
  cargoArrivals: number | null
  medianStayDays: number | null
  uniqueVessels: number | null
  cargoVessels: number | null
  vesselHours: number | null
  aisDark: boolean
  noData: boolean
}

export type PortMonthly = {
  port: PortSummary
  months: PortMonth[]
  mixByYear: Record<string, Record<string, number>>
  mixSource: string
  dataThrough: string
  updating: boolean
  updateError: string | null
}

export type PortStay = {
  vesselId: string
  name: string | null
  flag: string | null
  type: string | null
  arrival: string
  departure: string
  hours: number
  visits: number
}

export function listPorts(signal?: AbortSignal): Promise<PortSummary[]> {
  return request("/api/ports", { signal })
}

export function portMonthly(id: string, signal?: AbortSignal): Promise<PortMonthly> {
  return request(`/api/ports/${encodeURIComponent(id)}/monthly`, { signal })
}

export function portCalls(id: string, from: string, to: string, signal?: AbortSignal): Promise<PortStay[]> {
  return request(`/api/ports/${encodeURIComponent(id)}/calls?from=${from}&to=${to}`, { signal })
}
