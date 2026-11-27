import { Button } from "@ui-sdk/react/button"
import { SegmentedControl, SegmentedControlIndicator, SegmentedControlItem } from "@ui-sdk/react/segmented-control"
import { Select, SelectContent, SelectItem, SelectLabel, SelectTrigger, SelectValue } from "@ui-sdk/react/select"
import * as React from "react"
import { ApiError, listPorts, portCalls, portMonthly, type PortMonthly, type PortStay, type PortSummary } from "./api"
import { fmtDate, fmtHours, titleCase, todayIso } from "./format"
import type { Theme } from "./mapStyle"
import { MonthChart, SERIES_COLORS, compact, monthLabel, type Series } from "./MonthChart"

type ServerState = "waking" | "up" | "down"

function readParams() {
  const p = new URLSearchParams(location.search)
  return { port: p.get("port"), month: p.get("month"), year: p.get("year"), range: p.get("range") }
}

type Range = "all" | "3y"

function writeParams(port: string, month: string | null, year: string | null, range: Range) {
  const p = new URLSearchParams({ view: "ports", port })
  if (month) p.set("month", month)
  if (year) p.set("year", year)
  if (range !== "all") p.set("range", range)
  history.replaceState(null, "", `?${p}`)
}

function monthRange(m: string) {
  const [y, mo] = m.split("-").map(Number)
  const from = `${m}-01`
  const last = new Date(Date.UTC(y, mo, 0)).toISOString().slice(0, 10)
  const today = todayIso()
  return { from, to: last > today ? today : last }
}

function shiftMonth(m: string, by: number) {
  const [y, mo] = m.split("-").map(Number)
  const d = new Date(Date.UTC(y, mo - 1 + by, 1))
  return d.toISOString().slice(0, 7)
}

/** "20 Sep, 08:55" inside the chosen month's year; with the year when it differs. */
function shortDateTime(iso: string, month: string) {
  const d = new Date(iso)
  const sameYear = iso.slice(0, 4) === month.slice(0, 4)
  return new Intl.DateTimeFormat("en-GB", {
    day: "numeric",
    month: "short",
    year: sameYear ? undefined : "numeric",
    hour: "2-digit",
    minute: "2-digit",
    timeZone: "UTC",
  }).format(d)
}

const fmtInt = (v: number) => Math.round(v).toLocaleString("en-GB")
const fmtDays1 = (v: number) => `${v.toFixed(1)} d`

export function PortPage({ server, theme }: { server: ServerState; theme: Theme }) {
  const initial = React.useMemo(readParams, [])
  const [ports, setPorts] = React.useState<PortSummary[] | null>(null)
  const [portId, setPortId] = React.useState<string>(initial.port ?? "odesa")
  const [data, setData] = React.useState<PortMonthly | null>(null)
  const [loading, setLoading] = React.useState(false)
  const [error, setError] = React.useState<string | null>(null)
  const [hover, setHover] = React.useState<number | null>(null)
  const [month, setMonth] = React.useState<string | null>(initial.month)
  const [year, setYear] = React.useState<string | null>(initial.year)
  const [range, setRange] = React.useState<Range>(initial.range === "3y" ? "3y" : "all")

  React.useEffect(() => {
    if (server !== "up") return
    const ctrl = new AbortController()
    listPorts(ctrl.signal).then(setPorts, (e) => !ctrl.signal.aborted && setError(e instanceof ApiError ? e.message : "Could not load the ports."))
    return () => ctrl.abort()
  }, [server])

  // Load the port; while newer months are being fetched from GFW, check back every few seconds.
  React.useEffect(() => {
    if (server !== "up") return
    const ctrl = new AbortController()
    let timer: ReturnType<typeof setTimeout> | undefined
    let tries = 0
    setLoading(true)
    setError(null)
    async function load() {
      try {
        const d = await portMonthly(portId, ctrl.signal)
        if (ctrl.signal.aborted) return
        setData(d)
        setLoading(false)
        if (d.updating && tries++ < 20) timer = setTimeout(load, 6000)
      } catch (e) {
        if (ctrl.signal.aborted) return
        setLoading(false)
        setError(e instanceof ApiError ? e.message : "Could not load this port.")
      }
    }
    load()
    return () => {
      ctrl.abort()
      if (timer) clearTimeout(timer)
    }
  }, [server, portId])

  const current = data && data.port.id === portId ? data : null
  const months = current?.months ?? []
  const lastMonth = months.length ? months[months.length - 1].month : null
  const selectedMonth = month && months.some((m) => m.month === month) ? month : lastMonth
  const years = current ? Object.keys(current.mixByYear).sort().reverse() : []
  const defaultYear = years.find((y) => Number(y) < new Date().getUTCFullYear()) ?? years[0] ?? null
  const selectedYear = year && years.includes(year) ? year : defaultYear

  React.useEffect(() => {
    if (current) writeParams(portId, month, year, range)
  }, [current, portId, month, year, range])

  const colors = SERIES_COLORS[theme]
  const port = current?.port ?? ports?.find((p) => p.id === portId) ?? null
  // The charts show all months, or the last three years so recent events can be told apart.
  const start = range === "3y" ? Math.max(0, months.length - 36) : 0
  const shown = months.slice(start)
  const dark = shown.map((m) => m.aisDark)
  const noData = shown.map((m) => m.noData)
  const labels = shown.map((m) => m.month)
  const selectedIndex = selectedMonth && labels.includes(selectedMonth) ? labels.indexOf(selectedMonth) : null
  const numberedEvents = (port?.events ?? []).map((e, k) => ({ ...e, n: k + 1 }))

  // "Not downloaded" only affects presence; port visits were downloaded for every year.
  const noGaps = shown.map(() => false)
  const charts: { title: string; series: Series[]; format: (v: number) => string; presence: boolean; robust?: boolean }[] = []
  if (port?.hasPortVisits) {
    charts.push({
      title: "Arrivals per month",
      format: fmtInt,
      presence: false,
      series: [
        { key: "all", label: "All types", color: colors.primary, values: shown.map((m) => m.arrivals) },
        { key: "cargo", label: "Cargo", color: colors.secondary, values: shown.map((m) => m.cargoArrivals) },
      ],
    })
  }
  charts.push({
    title: "Unique vessels per month",
    format: fmtInt,
    presence: true,
    series: [
      { key: "all", label: "All types", color: colors.primary, values: shown.map((m) => m.uniqueVessels) },
      { key: "cargo", label: "Cargo (incl. tankers)", color: colors.secondary, values: shown.map((m) => m.cargoVessels) },
    ],
  })
  charts.push({
    title: "Vessel-hours per month",
    format: (v) => compact(v),
    presence: true,
    series: [{ key: "hours", label: "Vessel-hours", color: colors.primary, values: shown.map((m) => m.vesselHours) }],
  })
  if (port?.hasPortVisits) {
    charts.push({
      title: "Median stay in port (days)",
      format: fmtDays1,
      presence: false,
      robust: true,
      series: [{ key: "stay", label: "Median stay", color: colors.primary, values: shown.map((m) => m.medianStayDays) }],
    })
  }

  return (
    <main className="port-layout">
      <section className="port-bar" aria-label="Choose a port">
        <Select
          value={portId}
          onValueChange={(v) => {
            if (!v) return
            setPortId(v as string)
            setMonth(null)
            setYear(null)
            setHover(null)
          }}
          disabled={!ports}
          items={(ports ?? []).map((p) => ({ value: p.id, label: `${p.name} (${p.country})` }))}
        >
          <SelectLabel>Port</SelectLabel>
          <SelectTrigger className="port-select">
            <SelectValue />
          </SelectTrigger>
          <SelectContent>
            {(ports ?? []).map((p) => (
              <SelectItem key={p.id} value={p.id}>
                {p.name} ({p.country})
              </SelectItem>
            ))}
          </SelectContent>
        </Select>
        <SegmentedControl
          aria-label="Chart range"
          className="range-switch"
          value={range}
          onValueChange={(v) => {
            if (!v) return
            setRange(v as Range)
            setHover(null)
          }}
        >
          <SegmentedControlIndicator />
          <SegmentedControlItem value="all">2012 – today</SegmentedControlItem>
          <SegmentedControlItem value="3y">Last 3 years</SegmentedControlItem>
        </SegmentedControl>
        {current && (
          <p className="note">
            Data from Jan 2012 to {fmtDate(current.dataThrough)}; charts end at the last whole month.
            {current.updating && " Fetching the latest months from Global Fishing Watch…"}
          </p>
        )}
      </section>

      {error && (
        <div className="error-box" role="alert">
          <strong>This port could not be loaded.</strong>
          <p>{error}</p>
        </div>
      )}
      {current?.updateError && <p className="warn-note">{current.updateError}</p>}

      {port && (
        <section className="panel port-head" aria-labelledby="port-title">
          <div className="stack-sm">
            <h2 id="port-title" className="section-title">
              {port.name} ({port.country})
            </h2>
            <p className="note">{port.note}</p>
          </div>
          <ol className="event-list" aria-label="Conflict events, numbered as on the charts">
            {port.events.map((e, k) => (
              <li key={e.date}>
                <span className="event-badge" aria-hidden="true">{k + 1}</span>
                <span className="mono">{fmtDate(e.date)}</span> {e.label}
              </li>
            ))}
          </ol>
        </section>
      )}

      <section className={`chart-grid${loading && current ? " is-refreshing" : ""}`} aria-label="Monthly charts">
        {!current && loading && <p className="note">Loading the port…</p>}
        {current &&
          charts.map((c) => (
            <div key={c.title} className="panel chart-card">
              <MonthChart
                title={c.title}
                months={labels}
                series={c.series}
                format={c.format}
                events={numberedEvents}
                hint={port?.hasPortVisits ? "Click to list this month's ships" : undefined}
                dark={dark}
                noData={c.presence ? noData : noGaps}
                robust={c.robust}
                hover={hover}
                onHover={setHover}
                selected={selectedIndex}
                onSelect={(i) => setMonth(labels[i])}
                theme={theme}
              />
            </div>
          ))}
      </section>
      {current && dark.some(Boolean) && (
        <p className="note chart-note">
          Hatched months: AIS mostly stopped (vessel-hours under 2% of the two years before) while the port kept working, so
          they are not counted as zero traffic.
        </p>
      )}

      {current && (
        <div className="port-bottom">
          <VesselMix data={current} year={selectedYear} years={years} onYear={setYear} color={colors.primary} />
          {selectedMonth && (
            <ShipsThatCalled
              portId={portId}
              hasPortVisits={!!port?.hasPortVisits}
              month={selectedMonth}
              first={months[0].month}
              last={lastMonth!}
              onMonth={setMonth}
            />
          )}
        </div>
      )}

      {current && (
        <details className="panel more table-view">
          <summary>Monthly numbers as a table</summary>
          <div className="table-wrap tall" tabIndex={0} role="region" aria-label="Monthly numbers">
            <table>
              <thead>
                <tr>
                  <th scope="col">Month</th>
                  {port?.hasPortVisits && <th scope="col" className="num">Arrivals</th>}
                  {port?.hasPortVisits && <th scope="col" className="num">Cargo</th>}
                  {port?.hasPortVisits && <th scope="col" className="num">Median stay</th>}
                  <th scope="col" className="num">Vessels</th>
                  <th scope="col" className="num">Vessel-hours</th>
                  <th scope="col">Note</th>
                </tr>
              </thead>
              <tbody>
                {[...months].reverse().map((m) => (
                  <tr key={m.month}>
                    <th scope="row" className="mono nowrap">{monthLabel(m.month)}</th>
                    {port?.hasPortVisits && <td className="mono num">{m.arrivals ?? "–"}</td>}
                    {port?.hasPortVisits && <td className="mono num">{m.cargoArrivals ?? "–"}</td>}
                    {port?.hasPortVisits && <td className="mono num">{m.medianStayDays == null ? "–" : fmtDays1(m.medianStayDays)}</td>}
                    <td className="mono num">{m.uniqueVessels ?? "–"}</td>
                    <td className="mono num">{m.vesselHours == null ? "–" : fmtInt(m.vesselHours)}</td>
                    <td>{m.aisDark ? "No AIS" : m.noData ? "Not downloaded" : ""}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </details>
      )}
    </main>
  )
}

// ------------------------------------------------------------------ vessel mix

function VesselMix({
  data,
  year,
  years,
  onYear,
  color,
}: {
  data: PortMonthly
  year: string | null
  years: string[]
  onYear: (y: string) => void
  color: string
}) {
  const mix = year ? (data.mixByYear[year] ?? {}) : {}
  const rows = Object.entries(mix).sort((a, b) => b[1] - a[1])
  const max = Math.max(1, ...rows.map((r) => r[1]))
  const total = rows.reduce((s, r) => s + r[1], 0)
  return (
    <section className="panel stack" aria-labelledby="mix-title">
      <div className="row-between">
        <h3 id="mix-title" className="section-title">Vessel mix</h3>
        <Select value={year} onValueChange={(v) => v && onYear(v as string)} items={years.map((y) => ({ value: y, label: y }))}>
          <SelectLabel className="sr-only">Year</SelectLabel>
          <SelectTrigger className="year-select" aria-label="Year">
            <SelectValue />
          </SelectTrigger>
          <SelectContent>
            {years.map((y) => (
              <SelectItem key={y} value={y}>
                {y}
              </SelectItem>
            ))}
          </SelectContent>
        </Select>
      </div>
      <p className="note">
        Unique ships by type in {year}, from {data.mixSource === "presence" ? "AIS presence in the port box" : "port calls"}: {total.toLocaleString("en-GB")} in all.
      </p>
      {rows.length === 0 ? (
        <p className="note">No ships recorded in {year}.</p>
      ) : (
        <ul className="bars" aria-label={`Vessel mix in ${year}`}>
          {rows.map(([type, n]) => (
            <li key={type}>
              <span className="bar-label">{titleCase(type)}</span>
              <span className="bar-track">
                <span className="bar" style={{ width: `${(n / max) * 100}%`, background: color }} />
                <span className="bar-value mono">{n.toLocaleString("en-GB")}</span>
              </span>
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}

// ------------------------------------------------------------------ ships that called

function ShipsThatCalled({
  portId,
  hasPortVisits,
  month,
  first,
  last,
  onMonth,
}: {
  portId: string
  hasPortVisits: boolean
  month: string
  first: string
  last: string
  onMonth: (m: string) => void
}) {
  const [stays, setStays] = React.useState<PortStay[] | null>(null)
  const [error, setError] = React.useState<string | null>(null)
  const { from, to } = monthRange(month)

  React.useEffect(() => {
    if (!hasPortVisits) return
    const ctrl = new AbortController()
    setStays(null)
    setError(null)
    portCalls(portId, from, to, ctrl.signal).then(
      (s) => !ctrl.signal.aborted && setStays(s),
      (e) => !ctrl.signal.aborted && setError(e instanceof ApiError ? e.message : "Could not load the ships."),
    )
    return () => ctrl.abort()
  }, [portId, from, to, hasPortVisits])

  // Ships that arrived this month first; then the ones already in port (some stay for years).
  const arrived = (stays ?? []).filter((s) => s.arrival >= `${from}T00:00:00Z`)
  const before = (stays ?? []).filter((s) => s.arrival < `${from}T00:00:00Z`).sort((a, b) => b.arrival.localeCompare(a.arrival))
  const ordered = [...arrived, ...before]

  return (
    <section className="panel stack" aria-labelledby="calls-title">
      <div className="row-between">
        <h3 id="calls-title" className="section-title">Ships in port, {monthLabel(month)}</h3>
        <span className="month-nav">
          <Button data-variant="ghost" aria-label="Previous month" disabled={month <= first} onClick={() => onMonth(shiftMonth(month, -1))}>
            ‹
          </Button>
          <Button data-variant="ghost" aria-label="Next month" disabled={month >= last} onClick={() => onMonth(shiftMonth(month, 1))}>
            ›
          </Button>
        </span>
      </div>
      {!hasPortVisits ? (
        <p className="note">GFW records no port visits here, so there is no list of ships that called. The charts use AIS presence instead.</p>
      ) : error ? (
        <p className="error-box" role="alert">{error}</p>
      ) : stays == null ? (
        <p className="note">Loading…</p>
      ) : stays.length === 0 ? (
        <p className="note">No port calls this month.</p>
      ) : (
        <>
          <p className="note">
            {arrived.length} arrived this month and {stays.length - arrived.length} were already in port. Click a ship to see its
            route for the month.
          </p>
          <div className="table-wrap tall" tabIndex={0} role="region" aria-label={`Ships in port, ${monthLabel(month)}`}>
            <table>
              <thead>
                <tr>
                  <th scope="col">Ship</th>
                  <th scope="col">Type</th>
                  <th scope="col">Arrived (UTC)</th>
                  <th scope="col">Left (UTC)</th>
                  <th scope="col" className="num">Stay</th>
                </tr>
              </thead>
              <tbody>
                {ordered.map((s, k) => (
                  <tr key={s.vesselId + s.arrival} className={k === arrived.length && k > 0 ? "row-break" : undefined}>
                    <th scope="row">
                      <a href={`?vessel=${encodeURIComponent(s.vesselId)}&from=${from}&to=${to}`}>{s.name ?? "Unnamed"}</a>
                      {s.flag && <span className="note"> · {s.flag}</span>}
                    </th>
                    <td>{s.type ? titleCase(s.type.replace(/_/g, " ")) : "–"}</td>
                    <td className="mono nowrap">{shortDateTime(s.arrival, month)}</td>
                    <td className="mono nowrap">{shortDateTime(s.departure, month)}</td>
                    <td className="mono num nowrap">{fmtHours(s.hours)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </>
      )}
    </section>
  )
}
