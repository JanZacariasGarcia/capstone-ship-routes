import { useAsyncOptions } from "@ui-sdk/react/async-options"
import { Button } from "@ui-sdk/react/button"
import {
  Combobox,
  ComboboxContent,
  ComboboxEmpty,
  ComboboxInput,
  ComboboxItem,
  ComboboxLabel,
  ComboboxList,
  ComboboxStatus,
} from "@ui-sdk/react/combobox"
import { DateInput } from "@ui-sdk/react/date-input"
import { Field, FieldDescription, FieldLabel } from "@ui-sdk/react/field"
import { Progress, ProgressIndicator, ProgressLabel, ProgressTrack } from "@ui-sdk/react/progress"
import { SegmentedControl, SegmentedControlIndicator, SegmentedControlItem } from "@ui-sdk/react/segmented-control"
import { Tabs, TabsList, TabsTab } from "@ui-sdk/react/tabs"
import * as React from "react"
import { API_URL, ApiError, getRouteJob, getVessel, health, searchVessels, startRoute, type Route, type RouteJob, type Vessel } from "./api"
import { daysBetween, fmtDate, fmtDateTime, fmtDays, fmtHours, portLabel, titleCase, todayIso, yearSpan } from "./format"
import { MAP_COLORS, rampCss, type Theme } from "./mapStyle"
import { PortPage } from "./PortPage"
import { RouteMap } from "./RouteMap"

const FIRST_DAY = "2012-01-01"
const LONG_RANGE_DAYS = 183
const ACCURACIES = [
  { value: "10", label: "10° · fast" },
  { value: "1.25", label: "~1° · slower" },
] as const

type ThemeChoice = "auto" | "light" | "dark"
type VesselItem = { value: string; label: string; vessel: Vessel }

// ------------------------------------------------------------------ small hooks

function readStore(key: string): string | null {
  try {
    return localStorage.getItem(key)
  } catch {
    return null
  }
}

function writeStore(key: string, value: string) {
  try {
    localStorage.setItem(key, value)
  } catch {
    /* storage unavailable */
  }
}

function useTheme(): [Theme, ThemeChoice, (t: ThemeChoice) => void] {
  const [choice, setChoice] = React.useState<ThemeChoice>(() => {
    const s = readStore("sr-theme")
    return s === "light" || s === "dark" ? s : "auto"
  })
  const [systemDark, setSystemDark] = React.useState(() => window.matchMedia("(prefers-color-scheme: dark)").matches)
  React.useEffect(() => {
    const mq = window.matchMedia("(prefers-color-scheme: dark)")
    const on = () => setSystemDark(mq.matches)
    mq.addEventListener("change", on)
    return () => mq.removeEventListener("change", on)
  }, [])
  React.useEffect(() => {
    if (choice === "auto") document.documentElement.removeAttribute("data-theme")
    else document.documentElement.setAttribute("data-theme", choice)
    writeStore("sr-theme", choice)
  }, [choice])
  const theme: Theme = choice === "auto" ? (systemDark ? "dark" : "light") : choice
  return [theme, choice, setChoice]
}

/** Render's free tier sleeps; ping /api/health until the server answers. */
function useServer(): ServerState {
  const [state, setState] = React.useState<ServerState>("waking")
  React.useEffect(() => {
    let stop = false
    const started = Date.now()
    async function ping() {
      while (!stop) {
        const ctrl = new AbortController()
        const t = setTimeout(() => ctrl.abort(), 10_000)
        const ok = await health(ctrl.signal)
        clearTimeout(t)
        if (stop) return
        if (ok) {
          setState("up")
          return
        }
        if (Date.now() - started > 120_000) setState("down")
        await new Promise((r) => setTimeout(r, 3000))
      }
    }
    ping()
    return () => {
      stop = true
    }
  }, [])
  return state
}

function vesselLabel(v: Vessel) {
  return [v.name ?? "Unnamed", v.flag].filter(Boolean).join(" · ")
}

function vesselDetail(v: Vessel) {
  return [
    v.type ? titleCase(v.type.replace(/_/g, " ")) : null,
    v.lengthM ? `${Math.round(v.lengthM)} m` : null,
    v.mmsi ? `MMSI ${v.mmsi}` : null,
    v.imo ? `IMO ${v.imo}` : null,
    yearSpan(v.firstSeen, v.lastSeen),
  ]
    .filter(Boolean)
    .join(" · ")
}

function readParams() {
  const p = new URLSearchParams(location.search)
  return { vessel: p.get("vessel"), from: p.get("from"), to: p.get("to"), acc: p.get("acc") }
}

// ------------------------------------------------------------------ app

type ServerState = "waking" | "up" | "down"
type View = "route" | "ports"

function RouteViewer({ server, theme }: { server: ServerState; theme: Theme }) {
  const initial = React.useMemo(readParams, [])

  const [vessel, setVessel] = React.useState<Vessel | null>(null)
  const [from, setFrom] = React.useState<string | null>(initial.from ?? "2023-08-04")
  const [to, setTo] = React.useState<string | null>(initial.to ?? "2023-08-28")
  const [accuracy, setAccuracy] = React.useState<string>(initial.acc === "1.25" ? "1.25" : "10")
  const [job, setJob] = React.useState<RouteJob | null>(null)
  const [error, setError] = React.useState<string | null>(null)
  const [route, setRoute] = React.useState<Route | null>(null)
  const pollRef = React.useRef<AbortController | null>(null)

  const today = todayIso()
  const days = from && to ? daysBetween(from, to) : 0
  const rangeError =
    !from || !to
      ? null
      : from > to
        ? "The start date is after the end date."
        : from < FIRST_DAY || to > today
          ? `Choose dates between ${fmtDate(FIRST_DAY)} and today.`
          : null
  const busy = job?.status === "queued" || job?.status === "running"
  const canRun = server === "up" && !!vessel && !!from && !!to && !rangeError && !busy

  const run = React.useCallback(
    async (v: Vessel, f: string, t: string, acc: string) => {
      pollRef.current?.abort()
      const ctrl = new AbortController()
      pollRef.current = ctrl
      setError(null)
      setRoute(null)
      const params = new URLSearchParams({ vessel: v.id, from: f, to: t })
      if (acc !== "10") params.set("acc", acc)
      history.replaceState(null, "", `?${params}`)
      try {
        let j = await startRoute({ vesselId: v.id, from: f, to: t, accuracyDeg: Number(acc) })
        setJob(j)
        while (j.status === "queued" || j.status === "running") {
          await new Promise((r) => setTimeout(r, 1500))
          if (ctrl.signal.aborted) return
          j = await getRouteJob(j.jobId, ctrl.signal)
          setJob(j)
        }
        if (j.status === "failed") setError(j.error ?? "Building the route failed.")
        if (j.route) setRoute(j.route)
      } catch (e) {
        if (ctrl.signal.aborted) return
        setError(e instanceof ApiError ? e.message : "Something went wrong while building the route.")
        setJob(null)
      }
    },
    [],
  )

  // Deep link: ?vessel=<id>&from=YYYY-MM-DD&to=YYYY-MM-DD (the port page links here).
  React.useEffect(() => {
    if (server !== "up" || !initial.vessel) return
    const ctrl = new AbortController()
    getVessel(initial.vessel, ctrl.signal).then(
      (v) => {
        setVessel(v)
        if (initial.from && initial.to) run(v, initial.from, initial.to, initial.acc === "1.25" ? "1.25" : "10")
      },
      () => setError("That ship could not be found."),
    )
    return () => ctrl.abort()
  }, [server, initial, run])

  React.useEffect(() => () => pollRef.current?.abort(), [])

  return (
      <main className="layout">
        <aside className="side">
          <section className="panel stack" aria-labelledby="choose-title">
            <h2 id="choose-title" className="section-title">Choose a ship and dates</h2>
            <ShipPicker vessel={vessel} onChange={setVessel} disabled={server !== "up"} />
            <div className="date-row">
              <Field>
                <FieldLabel>From</FieldLabel>
                <DateInput value={from} onValueChange={(v) => setFrom(v)} min={FIRST_DAY} max={today} />
              </Field>
              <Field>
                <FieldLabel>To</FieldLabel>
                <DateInput value={to} onValueChange={(v) => setTo(v)} min={FIRST_DAY} max={today} />
              </Field>
            </div>
            {rangeError && <p className="field-error" role="alert">{rangeError}</p>}
            {!rangeError && days > LONG_RANGE_DAYS && (
              <p className="warn-note" role="note">
                {days} days is a long range. It needs many calls to Global Fishing Watch and can take ten minutes or more.
              </p>
            )}
            <Field>
              <FieldLabel>Position detail</FieldLabel>
              <SegmentedControl value={accuracy} onValueChange={(v) => v && setAccuracy(v)}>
                <SegmentedControlIndicator />
                {ACCURACIES.map((a) => (
                  <SegmentedControlItem key={a.value} value={a.value}>
                    {a.label}
                  </SegmentedControlItem>
                ))}
              </SegmentedControl>
              <FieldDescription>Finer positions split each 10° tile into smaller ones, which takes more calls.</FieldDescription>
            </Field>
            <Button data-variant="solid" className="run-button" disabled={!canRun} onClick={() => vessel && from && to && run(vessel, from, to, accuracy)}>
              {busy ? "Building route…" : "Show route"}
            </Button>
            {job && busy && <BuildProgress job={job} />}
            {error && (
              <div className="error-box" role="alert">
                <strong>The route could not be built.</strong>
                <p>{error}</p>
              </div>
            )}
          </section>

          {route && <RouteDetails route={route} vessel={vessel} />}
        </aside>

        <section className="map-wrap" aria-label="Map" data-theme={theme}>
          <RouteMap route={route} theme={theme} />
          <MapLegend route={route} theme={theme} />
          {route && (
            <p className="accuracy-note">
              Positions are daily and accurate to about {route.accuracyDeg}°
            </p>
          )}
          {!route && !busy && <p className="map-empty">Choose a ship and dates to draw its route.</p>}
          {route && route.points.length === 0 && (
            <p className="map-empty">Global Fishing Watch has no positions for this ship in these dates.</p>
          )}
        </section>
      </main>
  )
}

function readView(): View {
  const p = new URLSearchParams(location.search)
  return p.get("view") === "ports" ? "ports" : "route"
}

export function App() {
  const [theme, themeChoice, setThemeChoice] = useTheme()
  const server = useServer()
  const [view, setView] = React.useState<View>(readView)

  function changeView(v: View) {
    setView(v)
    // Each view keeps its own link; switching starts the other one fresh.
    history.pushState(null, "", v === "ports" ? "?view=ports" : location.pathname)
  }

  React.useEffect(() => {
    const onPop = () => setView(readView())
    window.addEventListener("popstate", onPop)
    return () => window.removeEventListener("popstate", onPop)
  }, [])

  return (
    <div className="app" data-view={view}>
      <header className="masthead">
        <div className="masthead-text">
          <p className="eyebrow">Capstone · Maritime activity and conflict</p>
          <h1>{view === "ports" ? "Port traffic" : "Ship routes"}</h1>
          <p className="sub">
            {view === "ports"
              ? "How traffic at a port changed from 2012 to today, with conflict events marked, from Global Fishing Watch AIS data."
              : "Where a ship sailed between two dates, rebuilt day by day from Global Fishing Watch AIS data."}
          </p>
        </div>
        <div className="masthead-controls">
          <Tabs value={view} onValueChange={(v) => v && changeView(v as View)}>
            <TabsList aria-label="Pages" className="view-tabs">
              <TabsTab value="route">Route viewer</TabsTab>
              <TabsTab value="ports">Ports</TabsTab>
            </TabsList>
          </Tabs>
          <SegmentedControl
            className="theme-switch"
            aria-label="Colour theme"
            value={themeChoice}
            onValueChange={(v) => v && setThemeChoice(v as ThemeChoice)}
          >
            <SegmentedControlIndicator />
            <SegmentedControlItem value="auto">Auto</SegmentedControlItem>
            <SegmentedControlItem value="light">Light</SegmentedControlItem>
            <SegmentedControlItem value="dark">Dark</SegmentedControlItem>
          </SegmentedControl>
        </div>
      </header>

      {server !== "up" && (
        <div className="banner" role="status" data-kind={server}>
          {server === "waking"
            ? "Waking the server… this can take about a minute after a quiet spell."
            : `The server at ${API_URL} is not answering. Check that the API is running.`}
        </div>
      )}

      {view === "ports" ? <PortPage server={server} theme={theme} /> : <RouteViewer server={server} theme={theme} />}

      <footer className="footer">
        <p>
          Vessel data © <a href="https://globalfishingwatch.org">Global Fishing Watch</a>, licensed{" "}
          <a href="https://creativecommons.org/licenses/by-nc/4.0/">CC BY-NC 4.0</a>, non-commercial use only. Land: Natural Earth.
          {view === "ports"
            ? " Counts come from GFW port visits and AIS presence in a small box around each port; AIS coverage grew after 2012, so early years show fewer ships."
            : " Positions come from daily AIS presence in grid tiles, not from ship tracks; AIS coverage grew after 2012, so early years show fewer ships."}
        </p>
      </footer>
    </div>
  )
}

// ------------------------------------------------------------------ ship picker

function ShipPicker({ vessel, onChange, disabled }: { vessel: Vessel | null; onChange: (v: Vessel | null) => void; disabled: boolean }) {
  const options = useAsyncOptions<VesselItem>(
    async (query, { signal }) => {
      const list = await searchVessels(query, signal)
      return list.map((v) => ({ value: v.id, label: vesselLabel(v), vessel: v }))
    },
    { debounce: 300, minLength: 2 },
  )
  const known = React.useRef(new Map<string, Vessel>())
  for (const item of options.items as VesselItem[]) known.current.set(item.value, item.vessel)
  if (vessel) known.current.set(vessel.id, vessel)

  return (
    <div className="stack-sm">
      <Combobox
        items={options.items}
        filter={false}
        status={options.status}
        onQueryChange={options.setQuery}
        value={vessel?.id ?? null}
        onValueChange={(id) => onChange(id ? (known.current.get(id) ?? null) : null)}
        itemToLabel={(id: string) => {
          const v = known.current.get(id)
          return v ? vesselLabel(v) : id
        }}
        disabled={disabled}
      >
        <ComboboxLabel>Ship</ComboboxLabel>
        <ComboboxInput placeholder="Name, MMSI or IMO" />
        <ComboboxContent className="ship-results">
          <ComboboxStatus>
            {(state) =>
              state.status === "error"
                ? "Search failed. Is the server running?"
                : state.loading
                  ? "Searching Global Fishing Watch…"
                  : options.query.trim().length < 2
                    ? "Type at least two characters."
                    : `${state.count} ${state.count === 1 ? "match" : "matches"}`
            }
          </ComboboxStatus>
          <ComboboxEmpty>
            {(state) => (state.empty && !state.loading && state.query.trim().length >= 2 ? `No ships match “${state.query}”.` : null)}
          </ComboboxEmpty>
          <ComboboxList>
            {(state) =>
              (state.items as VesselItem[]).map((item) => (
                <ComboboxItem key={item.value} value={item.value} label={item.label} className="ship-option">
                  <span className="ship-name">{item.label}</span>
                  <span className="ship-meta">{vesselDetail(item.vessel)}</span>
                </ComboboxItem>
              ))
            }
          </ComboboxList>
        </ComboboxContent>
      </Combobox>
      <p className="note">
        {vessel ? vesselDetail(vessel) : "Common names match many ships; search by MMSI or IMO to be exact."}
      </p>
    </div>
  )
}

// ------------------------------------------------------------------ progress

function BuildProgress({ job }: { job: RouteJob }) {
  const p = job.progress
  const pct = p.daysTotal > 0 ? Math.round((p.daysLocated / p.daysTotal) * 100) : 0
  return (
    // While refining, every day is already located, so the bar would sit at 100%: show it as busy instead.
    <Progress value={job.status === "queued" || p.stage.startsWith("Refining") ? null : pct} className="build-progress">
      <ProgressLabel>{p.stage}</ProgressLabel>
      <ProgressTrack>
        <ProgressIndicator />
      </ProgressTrack>
      <p className="note mono" aria-live="polite">
        {p.tilesChecked} {p.tilesChecked === 1 ? "tile" : "tiles"} checked · {p.daysLocated} of {p.daysTotal} days located
      </p>
    </Progress>
  )
}

// ------------------------------------------------------------------ legend

function MapLegend({ route, theme }: { route: Route | null; theme: Theme }) {
  const c = MAP_COLORS[theme]
  if (!route) return null
  return (
    <div className="legend" aria-label="Map legend">
      <div className="legend-ramp">
        <span className="legend-label">Route by date</span>
        <span className="ramp" style={{ background: rampCss(theme) }} aria-hidden="true" />
        <span className="ramp-ends mono">
          <span>{fmtDate(route.from)}</span>
          <span>{fmtDate(route.to)}</span>
        </span>
      </div>
      <ul className="legend-keys">
        <li>
          <span className="key-dot" style={{ background: c.port }} aria-hidden="true" /> Port call (numbered)
        </li>
        <li>
          <svg width="22" height="8" aria-hidden="true">
            <line x1="1" y1="4" x2="21" y2="4" stroke={c.gap} strokeWidth="2" strokeDasharray="5 3" />
          </svg>
          AIS gap
        </li>
        <li>
          <svg width="22" height="8" aria-hidden="true">
            <line x1="1" y1="4" x2="21" y2="4" stroke={c.gap} strokeWidth="1.5" strokeDasharray="1 4" strokeLinecap="round" />
          </svg>
          Days without a position
        </li>
        <li>
          <span className="key-ring" style={{ borderColor: c.loiter }} aria-hidden="true" /> Loitering
        </li>
      </ul>
    </div>
  )
}

// ------------------------------------------------------------------ details

function RouteDetails({ route, vessel }: { route: Route; vessel: Vessel | null }) {
  const name = vessel?.name ?? route.vesselName ?? "This ship"
  return (
    <section className="panel stack" aria-labelledby="details-title">
      <div className="stack-sm">
        <p className="eyebrow">Route</p>
        <h2 id="details-title" className="section-title">
          {name}, {fmtDate(route.from)} – {fmtDate(route.to)}
        </h2>
        <dl className="stats">
          <div>
            <dt>Days located</dt>
            <dd>
              {route.points.length} / {route.points.length + route.missingDays.length}
            </dd>
          </div>
          <div>
            <dt>Port calls</dt>
            <dd>{route.portCalls.length}</dd>
          </div>
          <div>
            <dt>AIS gaps</dt>
            <dd>{route.gaps.length}</dd>
          </div>
        </dl>
      </div>

      {route.voyages.length > 0 && (
        <div className="stack-sm">
          <h3 className="sub-title">Asia–Europe legs</h3>
          <ul className="voyages">
            {route.voyages.map((v, i) => (
              <li key={i}>
                <span>
                  {portLabel({ port: v.fromPort, country: v.fromCountry })} → {portLabel({ port: v.toPort, country: v.toCountry })}
                </span>
                <span className="voyage-meta">
                  <span className="chip" data-kind={v.via.toLowerCase()}>
                    {v.via === "SUEZ" ? "via Suez" : v.via === "CAPE" ? "via Cape" : "route unclear"}
                  </span>
                  <span className="mono">{fmtDays(v.days)}</span>
                </span>
                <span className="note">{v.viaReason.replace(/^Called at (.+)$/, (_, p: string) => `Called at ${titleCase(p)}`)}</span>
              </li>
            ))}
          </ul>
        </div>
      )}

      <div className="stack-sm">
        <h3 className="sub-title">Port calls</h3>
        {route.portCalls.length === 0 ? (
          <p className="note">No port calls in these dates.</p>
        ) : (
          <div className="table-wrap" tabIndex={0} role="region" aria-label="Port calls">
            <table>
              <thead>
                <tr>
                  <th scope="col">#</th>
                  <th scope="col">Port</th>
                  <th scope="col">Arrived (UTC)</th>
                  <th scope="col">Left (UTC)</th>
                  <th scope="col" className="num">
                    In port
                  </th>
                </tr>
              </thead>
              <tbody>
                {route.portCalls.map((c, i) => (
                  <tr key={i}>
                    <td className="mono">{i + 1}</td>
                    <th scope="row">{portLabel(c)}</th>
                    <td className="mono">{fmtDateTime(c.arrival, false)}</td>
                    <td className="mono">{fmtDateTime(c.departure, false)}</td>
                    <td className="mono num nowrap">{fmtHours(c.hoursInPort)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>

      {route.legs.length > 0 && (
        <div className="stack-sm">
          <h3 className="sub-title">Voyage legs</h3>
          <ul className="legs">
            {route.legs.map((l, i) => (
              <li key={i}>
                <span>
                  {portLabel({ port: l.fromPort, country: l.fromCountry })} → {portLabel({ port: l.toPort, country: l.toCountry })}
                </span>
                <span className="mono">{fmtDays(l.days)}</span>
              </li>
            ))}
          </ul>
        </div>
      )}

      {route.loitering.length > 0 && (
        <details className="more">
          <summary>Loitering ({route.loitering.length})</summary>
          <ul className="legs">
            {route.loitering.map((l, i) => (
              <li key={i}>
                <span className="mono">{fmtDateTime(l.start)}</span>
                <span className="mono">
                  {fmtHours(l.hours)} · {l.avgSpeedKn.toFixed(1)} kn
                </span>
              </li>
            ))}
          </ul>
        </details>
      )}

      {route.missingDays.length > 0 && (
        <p className="note">
          No position on {route.missingDays.length} {route.missingDays.length === 1 ? "day" : "days"} (
          {route.missingDays.slice(0, 4).map(fmtDate).join(", ")}
          {route.missingDays.length > 4 ? "…" : ""}): the ship sent no AIS that GFW recorded, or it was outside the tiles searched.
        </p>
      )}

      <details className="more">
        <summary>How this route was built</summary>
        <p className="note">{route.method}</p>
        <p className="note mono">
          {route.stats.tileChecks} tile lookups · {route.stats.gfwCalls} GFW calls · {route.stats.cacheHits} from cache · {route.stats.seconds}s
        </p>
      </details>
    </section>
  )
}
