import * as React from "react"
import type { Theme } from "./mapStyle"

/** Series colours: the first two categorical slots of the reference palette. */
export const SERIES_COLORS = {
  light: { primary: "#2a78d6", secondary: "#eb6834" },
} as const

export type Series = {
  key: string
  label: string
  color: string
  values: (number | null)[]
}

type Props = {
  title: string
  months: string[]
  series: Series[]
  format: (v: number) => string
  /** Conflict events; {@code n} is the number shown, matching the page's event list. */
  events: { date: string; label: string; n: number }[]
  /** Text under the tooltip, e.g. what clicking does. */
  hint?: string
  /** Cap the axis at 3× the 95th percentile; higher months get a ▲ at the top edge. */
  robust?: boolean
  dark: boolean[]
  noData: boolean[]
  hover: number | null
  onHover: (i: number | null) => void
  selected: number | null
  onSelect: (i: number) => void
  theme: Theme
  height?: number
}

const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]

export function monthLabel(m: string) {
  const [y, mo] = m.split("-")
  return `${MONTHS[Number(mo) - 1]} ${y}`
}

/** A round step giving about four intervals, and the axis top it implies. */
function niceScale(v: number) {
  if (v <= 0) return { max: 1, step: 0.25 }
  const raw = v / 4
  const p = Math.pow(10, Math.floor(Math.log10(raw)))
  const step = [1, 2, 2.5, 5, 10].map((m) => m * p).find((s) => s >= raw) ?? 10 * p
  return { max: Math.ceil(v / step) * step, step }
}

export function compact(v: number) {
  if (Math.abs(v) >= 1_000_000) return `${+(v / 1_000_000).toFixed(1)}M`
  if (Math.abs(v) >= 10_000) return `${+(v / 1000).toFixed(0)}K`
  return v.toLocaleString("en-GB", { maximumFractionDigits: 1 })
}

/** Runs of consecutive true values, as [start, end] index pairs. */
function runs(flags: boolean[]) {
  const out: [number, number][] = []
  let start = -1
  flags.forEach((f, i) => {
    if (f && start < 0) start = i
    if (!f && start >= 0) {
      out.push([start, i - 1])
      start = -1
    }
  })
  if (start >= 0) out.push([start, flags.length - 1])
  return out
}

function useWidth(ref: React.RefObject<HTMLElement | null>) {
  const [w, setW] = React.useState(600)
  React.useLayoutEffect(() => {
    if (!ref.current) return
    const el = ref.current
    setW(el.clientWidth)
    const ro = new ResizeObserver(() => setW(el.clientWidth))
    ro.observe(el)
    return () => ro.disconnect()
  }, [ref])
  return w
}

export function MonthChart(props: Props) {
  const { months, series, format, events, dark, noData, hover, onHover, selected, onSelect } = props
  const wrap = React.useRef<HTMLDivElement>(null)
  const width = useWidth(wrap)
  const id = React.useId().replace(/:/g, "")
  const height = props.height ?? 210
  const n = months.length

  const usable = (i: number) => !dark[i] && !noData[i]
  const all = series.flatMap((s) => s.values.filter((v, i): v is number => v != null && usable(i)))
  let maxV = Math.max(0, ...all)
  if (props.robust && all.length > 20) {
    const sorted = [...all].sort((a, b) => a - b)
    const cap = sorted[Math.floor(sorted.length * 0.95)] * 3
    if (cap > 0 && cap < maxV) maxV = cap
  }
  const { max: yMax, step: yStep } = niceScale(maxV)
  const offScale = (v: number) => v > yMax
  const [active, setActive] = React.useState(false)
  const left = 46
  const right = width < 480 ? 12 : 64
  const innerW = Math.max(10, width - left - right)
  const band = innerW / Math.max(1, n)
  const x = (i: number) => left + (i + 0.5) * band

  const eventX = (date: string) => {
    const i = months.indexOf(date.slice(0, 7))
    if (i < 0) return null
    const day = Number(date.slice(8, 10))
    return left + (i + (day - 1) / 31) * band
  }
  // Event markers that would overlap stack upwards, one row each.
  const rowEnds: number[] = []
  const placed = events
    .map((e) => ({ e, ex: eventX(e.date) }))
    .filter((p): p is { e: (typeof events)[number]; ex: number } => p.ex != null)
    .map((p) => {
      let row = 0
      while (rowEnds[row] != null && p.ex - rowEnds[row] < 16) row++
      rowEnds[row] = p.ex
      return { ...p, row }
    })
  const top = placed.length ? 8 + 15 * rowEnds.length : 10
  const bottom = 24
  const innerH = height - top - bottom
  const y = (v: number) => top + innerH - (Math.min(v, yMax) / yMax) * innerH
  const ticks = Array.from({ length: Math.round(yMax / yStep) + 1 }, (_, k) => k * yStep)

  // Year ticks.
  const yearStep = n <= 48 ? 1 : innerW < 420 ? 4 : 2
  const yearTicks = months
    .map((m, i) => ({ m, i }))
    .filter(({ m }) => m.endsWith("-01") && Number(m.slice(0, 4)) % yearStep === 0)

  // Lines broken wherever a value is missing, AIS is off or the month was never downloaded.
  const paths = series.map((s) => {
    const segs: string[] = []
    const dots: [number, number][] = []
    let cur: [number, number][] = []
    const flush = () => {
      if (cur.length === 1) dots.push(cur[0])
      if (cur.length > 1) segs.push("M" + cur.map(([a, b]) => `${a.toFixed(1)},${b.toFixed(1)}`).join("L"))
      cur = []
    }
    s.values.forEach((v, i) => {
      if (v == null || !usable(i)) flush()
      else cur.push([x(i), y(v)])
    })
    flush()
    return { s, d: segs.join(" "), dots }
  })

  // End labels at each series' last usable value, unless they would collide.
  const ends = series
    .map((s) => {
      for (let i = n - 1; i >= 0; i--) {
        const v = s.values[i]
        if (v != null && usable(i)) return { s, i, v, py: y(v) }
      }
      return null
    })
    .filter((e): e is NonNullable<typeof e> => e != null)
  const endsFit = right > 20 && ends.every((a, k) => ends.every((b, j) => j === k || Math.abs(a.py - b.py) >= 14))

  const darkRuns = runs(dark)
  const gapRuns = runs(noData)

  function indexAt(clientX: number) {
    const rect = wrap.current!.getBoundingClientRect()
    const px = clientX - rect.left
    const i = Math.floor((px - left) / band)
    return i >= 0 && i < n ? i : null
  }

  function onKey(e: React.KeyboardEvent) {
    const cur = hover ?? selected ?? n - 1
    if (e.key === "ArrowLeft") {
      onHover(Math.max(0, cur - 1))
      e.preventDefault()
    } else if (e.key === "ArrowRight") {
      onHover(Math.min(n - 1, cur + 1))
      e.preventDefault()
    } else if (e.key === "Enter" || e.key === " ") {
      onSelect(cur)
      e.preventDefault()
    } else if (e.key === "Escape") {
      onHover(null)
    }
  }

  const h = hover != null && hover >= 0 && hover < n ? hover : null
  const tipLeft = h != null ? Math.min(Math.max(x(h) + 12, 0), width - 190) : 0
  const tipFlip = h != null && x(h) + 200 > width
  const status = h == null ? null : dark[h] ? "No AIS this month" : noData[h] ? "Not downloaded" : null

  return (
    <figure className="chart">
      <figcaption className="chart-head">
        <span className="chart-title">{props.title}</span>
        <span className="chart-legend">
          {series.length > 1 &&
            series.map((s) => (
              <span key={s.key} className="legend-item">
                <svg width="16" height="8" aria-hidden="true">
                  <line x1="1" y1="4" x2="15" y2="4" stroke={s.color} strokeWidth="2" strokeLinecap="round" />
                </svg>
                {s.label}
              </span>
            ))}
          {darkRuns.length > 0 && (
            <span className="legend-item">
              <svg width="14" height="10" aria-hidden="true">
                <rect width="14" height="10" fill={`url(#hatch-${id})`} stroke="var(--rule)" />
              </svg>
              No AIS
            </span>
          )}
          {series.some((s) => s.values.some((v, i) => v != null && usable(i) && offScale(v))) && (
            <span className="legend-item">▲ Above the scale (hover for the value)</span>
          )}
          {gapRuns.length > 0 && (
            <span className="legend-item">
              <span className="key-gap" aria-hidden="true" /> Not downloaded
            </span>
          )}
        </span>
      </figcaption>
      <div
        ref={wrap}
        className="chart-plot"
        tabIndex={0}
        role="img"
        aria-label={`${props.title}, ${monthLabel(months[0])} to ${monthLabel(months[n - 1])}. Use the arrow keys to read months${props.hint ? " and Enter to choose one" : ""}.`}
        onPointerMove={(e) => {
          setActive(true)
          onHover(indexAt(e.clientX))
        }}
        onPointerLeave={() => {
          setActive(false)
          onHover(null)
        }}
        onFocus={() => setActive(true)}
        onClick={(e) => {
          const i = indexAt(e.clientX)
          if (i != null) onSelect(i)
        }}
        onKeyDown={onKey}
        onBlur={() => {
          setActive(false)
          onHover(null)
        }}
      >
        <svg width={width} height={height} aria-hidden="true">
          <defs>
            <pattern id={`hatch-${id}`} width="6" height="6" patternUnits="userSpaceOnUse" patternTransform="rotate(45)">
              <line x1="0" y1="0" x2="0" y2="6" stroke="var(--ink-soft)" strokeWidth="1.2" strokeOpacity="0.45" />
            </pattern>
          </defs>
          {/* Gridlines and y ticks */}
          {ticks.map((t) => (
            <g key={t}>
              <line x1={left} x2={left + innerW} y1={y(t)} y2={y(t)} stroke="var(--rule)" strokeWidth="1" />
              <text x={left - 6} y={y(t)} dy="0.32em" textAnchor="end" className="tick">
                {compact(t)}
              </text>
            </g>
          ))}
          {/* Missing downloads, then months without AIS */}
          {gapRuns.map(([a, b]) => (
            <rect key={`g${a}`} x={left + a * band} y={top} width={(b - a + 1) * band} height={innerH} className="band-gap" />
          ))}
          {darkRuns.map(([a, b]) => (
            <rect key={`d${a}`} x={left + a * band} y={top} width={(b - a + 1) * band} height={innerH} fill={`url(#hatch-${id})`} />
          ))}
          {/* Selected month */}
          {selected != null && selected < n && (
            <rect x={left + selected * band} y={top} width={Math.max(band, 2)} height={innerH} className="band-selected" />
          )}
          {/* Conflict events, numbered as in the event list */}
          {placed.map(({ e, ex, row }) => {
            const cy = top - 12 - 15 * row
            return (
              <g key={e.date}>
                <line x1={ex} x2={ex} y1={cy + 7} y2={top + innerH} className="event-rule" />
                <circle cx={ex} cy={cy} r="7" className="event-dot" />
                <text x={ex} y={cy} dy="0.35em" textAnchor="middle" className="event-num">
                  {e.n}
                </text>
                <title>{`${e.n}. ${e.label} (${e.date})`}</title>
              </g>
            )
          })}
          {/* Series */}
          {paths.map(({ s, d, dots }) => (
            <g key={s.key}>
              <path d={d} fill="none" stroke={s.color} strokeWidth="2" strokeLinejoin="round" strokeLinecap="round" />
              {dots.map(([a, b], k) => (
                <circle key={k} cx={a} cy={b} r="2" fill={s.color} />
              ))}
            </g>
          ))}
          {/* Months above the capped axis */}
          {series.map((s) =>
            s.values.map((v, i) =>
              v != null && usable(i) && offScale(v) ? (
                <path key={`${s.key}-o${i}`} d={`M${x(i) - 4},${top + 1}L${x(i) + 4},${top + 1}L${x(i)},${top - 6}Z`} fill={s.color} />
              ) : null,
            ),
          )}
          {/* End labels */}
          {endsFit &&
            ends.map((e) => (
              <text key={e.s.key} x={x(e.i) + 6} y={e.py} dy="0.32em" className="end-label">
                {format(e.v)}
              </text>
            ))}
          {/* Year axis */}
          <line x1={left} x2={left + innerW} y1={top + innerH} y2={top + innerH} stroke="var(--ink-soft)" strokeWidth="1" />
          {yearTicks.map(({ m, i }) => (
            <text key={m} x={left + i * band} y={height - 6} textAnchor="middle" className="tick">
              {m.slice(0, 4)}
            </text>
          ))}
          {/* Crosshair */}
          {h != null && (
            <g>
              <line x1={x(h)} x2={x(h)} y1={top} y2={top + innerH} stroke="var(--ink-soft)" strokeWidth="1" />
              {usable(h) &&
                series.map((s) =>
                  s.values[h] != null ? (
                    <circle key={s.key} cx={x(h)} cy={y(s.values[h]!)} r="4" fill={s.color} stroke="var(--surface)" strokeWidth="2" />
                  ) : null,
                )}
            </g>
          )}
        </svg>
        {h != null && active && (
          <div className="chart-tip" style={tipFlip ? { left: Math.max(0, x(h) - 198) } : { left: tipLeft }} role="presentation">
            <div className="tip-month">{monthLabel(months[h])}</div>
            {status && <div className="tip-status">{status}</div>}
            {series.map((s) => (
              <div key={s.key} className="tip-row">
                <svg width="14" height="8" aria-hidden="true">
                  <line x1="1" y1="4" x2="13" y2="4" stroke={s.color} strokeWidth="2" strokeLinecap="round" />
                </svg>
                <strong>{s.values[h] == null ? "–" : format(s.values[h]!)}</strong>
                <span>{s.label}</span>
              </div>
            ))}
            {props.hint && <div className="tip-hint">{props.hint}</div>}
          </div>
        )}
      </div>
    </figure>
  )
}
