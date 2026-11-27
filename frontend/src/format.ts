import type { PortCall } from "./api"

const dateFmt = new Intl.DateTimeFormat("en-GB", { day: "numeric", month: "short", year: "numeric", timeZone: "UTC" })
const dateTimeFmt = new Intl.DateTimeFormat("en-GB", {
  day: "numeric",
  month: "short",
  year: "numeric",
  hour: "2-digit",
  minute: "2-digit",
  timeZone: "UTC",
})

/** "4 Aug 2023" from "2023-08-04" or an ISO timestamp. */
export function fmtDate(iso: string) {
  return dateFmt.format(new Date(iso.length === 10 ? iso + "T00:00:00Z" : iso))
}

/** "4 Aug 2023, 02:20 UTC" (or without the zone, when a column header says UTC). */
export function fmtDateTime(iso: string, withZone = true) {
  return dateTimeFmt.format(new Date(iso)) + (withZone ? " UTC" : "")
}

export function fmtHours(h: number) {
  const n = Number(h)
  if (n >= 48) return `${(n / 24).toFixed(1)} days`
  return `${n.toFixed(n < 10 ? 1 : 0)} h`
}

export function fmtDays(d: number) {
  return `${d.toFixed(1)} days`
}

/** "TELOK RAMUNIA" → "Telok Ramunia". */
export function titleCase(s: string) {
  return s.toLowerCase().replace(/(^|[\s\-/(])([a-zà-ÿ])/g, (_, a: string, b: string) => a + b.toUpperCase())
}

export function portLabel(c: Pick<PortCall, "port" | "country">) {
  const name = c.port ? titleCase(c.port) : "Unnamed anchorage"
  return c.country ? `${name} (${c.country})` : name
}

export function daysBetween(from: string, to: string) {
  return Math.round((Date.parse(to + "T00:00:00Z") - Date.parse(from + "T00:00:00Z")) / 86_400_000) + 1
}

export function todayIso() {
  return new Date().toISOString().slice(0, 10)
}

export function yearSpan(first: string | null, last: string | null) {
  const a = first?.slice(0, 4)
  const b = last?.slice(0, 4)
  if (!a && !b) return ""
  return a === b ? `${a}` : `${a ?? "?"}–${b ?? "?"}`
}
