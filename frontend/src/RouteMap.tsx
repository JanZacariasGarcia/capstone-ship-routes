import { AttributionControl, Map as MlMap, Marker, NavigationControl, Popup, type GeoJSONSource, type MapLayerMouseEvent } from "maplibre-gl"
import * as React from "react"
import type { PortCall, Route } from "./api"
import { fmtDate, fmtDateTime, fmtHours, portLabel } from "./format"
import { MAP_COLORS, applyBaseTheme, baseStyle, rampExpression, type Theme } from "./mapStyle"
import { routeGeo } from "./routeGeo"

const EMPTY: GeoJSON.FeatureCollection = { type: "FeatureCollection", features: [] }
const SOURCES = ["route-segments", "route-points", "route-gaps", "route-loitering"] as const

/** Popup body built from text nodes only, so no GFW string is ever parsed as HTML. */
function popupBody(title: string, rows: [string, string][]) {
  const root = document.createElement("div")
  root.className = "map-popup"
  const h = document.createElement("strong")
  h.textContent = title
  root.appendChild(h)
  const dl = document.createElement("dl")
  for (const [k, v] of rows) {
    const dt = document.createElement("dt")
    dt.textContent = k
    const dd = document.createElement("dd")
    dd.textContent = v
    dl.append(dt, dd)
  }
  root.appendChild(dl)
  return root
}

function addRouteLayers(map: MlMap, theme: Theme) {
  const c = MAP_COLORS[theme]
  for (const id of SOURCES) {
    if (!map.getSource(id)) map.addSource(id, { type: "geojson", data: EMPTY })
  }
  map.addLayer({
    id: "route-missing",
    type: "line",
    source: "route-segments",
    filter: ["==", ["get", "missing"], true],
    layout: { "line-cap": "round" },
    paint: { "line-color": c.gap, "line-width": 1.5, "line-dasharray": [0.5, 2.5], "line-opacity": 0.8 },
  })
  map.addLayer({
    id: "route-line",
    type: "line",
    source: "route-segments",
    filter: ["==", ["get", "missing"], false],
    layout: { "line-cap": "round", "line-join": "round" },
    paint: { "line-color": rampExpression(theme, "t"), "line-width": 2.5 },
  })
  map.addLayer({
    id: "route-gaps",
    type: "line",
    source: "route-gaps",
    paint: { "line-color": c.gap, "line-width": 2, "line-dasharray": [3, 2] },
  })
  map.addLayer({
    id: "route-points",
    type: "circle",
    source: "route-points",
    paint: {
      "circle-radius": 4,
      "circle-color": rampExpression(theme, "t"),
      "circle-stroke-color": c.halo,
      "circle-stroke-width": 1.5,
    },
  })
  map.addLayer({
    id: "route-loitering",
    type: "circle",
    source: "route-loitering",
    paint: {
      "circle-radius": 4,
      "circle-color": "rgba(0,0,0,0)",
      "circle-stroke-color": c.loiter,
      "circle-stroke-width": 2,
    },
  })
  // Invisible, wider hit targets for hovering.
  map.addLayer({
    id: "route-points-hit",
    type: "circle",
    source: "route-points",
    paint: { "circle-radius": 11, "circle-opacity": 0 },
  })
  map.addLayer({
    id: "route-gaps-hit",
    type: "line",
    source: "route-gaps",
    paint: { "line-width": 14, "line-opacity": 0 },
  })
}

function applyRouteTheme(map: MlMap, theme: Theme) {
  const c = MAP_COLORS[theme]
  if (!map.getLayer("route-line")) return
  map.setPaintProperty("route-line", "line-color", rampExpression(theme, "t"))
  map.setPaintProperty("route-points", "circle-color", rampExpression(theme, "t"))
  map.setPaintProperty("route-points", "circle-stroke-color", c.halo)
  map.setPaintProperty("route-missing", "line-color", c.gap)
  map.setPaintProperty("route-gaps", "line-color", c.gap)
  map.setPaintProperty("route-loitering", "circle-stroke-color", c.loiter)
}

type CallGroup = { calls: PortCall[]; indexes: number[] }

/** Calls at the same port (within ~25 km) share one marker, so repeat visits do not stack up. */
function groupCalls(calls: PortCall[]): CallGroup[] {
  const groups: CallGroup[] = []
  calls.forEach((c, i) => {
    const g = groups.find((x) => {
      const a = x.calls[0]
      return (c.anchorageId && c.anchorageId === a.anchorageId) || (Math.abs(a.lat - c.lat) < 0.25 && Math.abs(a.lon - c.lon) < 0.25)
    })
    if (g) {
      g.calls.push(c)
      g.indexes.push(i + 1)
    } else {
      groups.push({ calls: [c], indexes: [i + 1] })
    }
  })
  return groups
}

/** [1,2,3,5] → "1–3, 5". */
function numbers(ns: number[]) {
  const parts: string[] = []
  for (let i = 0; i < ns.length; ) {
    let j = i
    while (j + 1 < ns.length && ns[j + 1] === ns[j] + 1) j++
    parts.push(j > i ? `${ns[i]}–${ns[j]}` : `${ns[i]}`)
    i = j + 1
  }
  return parts.join(", ")
}

export function RouteMap({ route, theme }: { route: Route | null; theme: Theme }) {
  const el = React.useRef<HTMLDivElement>(null)
  const mapRef = React.useRef<MlMap | null>(null)
  const [loaded, setLoaded] = React.useState(false)
  const markers = React.useRef<Marker[]>([])
  const themeRef = React.useRef(theme)
  themeRef.current = theme

  React.useEffect(() => {
    if (!el.current) return
    const map = new MlMap({
      container: el.current,
      style: baseStyle(themeRef.current),
      center: [40, 15],
      zoom: 1,
      minZoom: 0.5,
      maxZoom: 8,
      renderWorldCopies: true,
      attributionControl: false,
      dragRotate: false,
      pitchWithRotate: false,
    })
    map.touchZoomRotate.disableRotation()
    map.addControl(new NavigationControl({ showCompass: false }), "top-right")
    map.addControl(
      new AttributionControl({
        compact: true,
        customAttribution: "Vessel data: Global Fishing Watch (CC BY-NC 4.0)",
      }),
      "bottom-right",
    )
    const hover = new Popup({ closeButton: false, closeOnClick: false, offset: 10, className: "map-tip" })

    map.on("load", () => {
      addRouteLayers(map, themeRef.current)
      setLoaded(true)
    })
    map.on("mousemove", "route-points-hit", (e: MapLayerMouseEvent) => {
      const f = e.features?.[0]
      if (!f) return
      const p = f.properties as { date: string; hours: number; speedKn: number; accuracyDeg: number }
      map.getCanvas().style.cursor = "default"
      hover
        .setLngLat((f.geometry as GeoJSON.Point).coordinates as [number, number])
        .setDOMContent(
          popupBody(fmtDate(p.date), [
            ["Hours seen", fmtHours(p.hours)],
            ["Average speed", `${p.speedKn.toFixed(1)} kn`],
            ["Position", `within about ${p.accuracyDeg}°`],
          ]),
        )
        .addTo(map)
    })
    map.on("mousemove", "route-gaps-hit", (e: MapLayerMouseEvent) => {
      const f = e.features?.[0]
      if (!f) return
      const p = f.properties as { start: string; end: string; hours: number; distanceKm: number | null; intentional: boolean | string | null }
      const rows: [string, string][] = [
        ["From", fmtDateTime(p.start)],
        ["To", fmtDateTime(p.end)],
        ["Duration", fmtHours(p.hours)],
      ]
      if (p.distanceKm != null) rows.push(["Distance", `${Math.round(Number(p.distanceKm)).toLocaleString("en-GB")} km`])
      if (p.intentional != null && p.intentional !== "null") {
        rows.push(["GFW flags as likely deliberate", String(p.intentional) === "true" ? "Yes" : "No"])
      }
      hover.setLngLat(e.lngLat).setDOMContent(popupBody("AIS gap", rows)).addTo(map)
    })
    map.on("mousemove", "route-loitering", (e: MapLayerMouseEvent) => {
      const f = e.features?.[0]
      if (!f) return
      const p = f.properties as { start: string; hours: number; avgSpeedKn: number }
      hover
        .setLngLat((f.geometry as GeoJSON.Point).coordinates as [number, number])
        .setDOMContent(
          popupBody("Loitering", [
            ["Started", fmtDateTime(p.start)],
            ["Duration", fmtHours(p.hours)],
            ["Average speed", `${Number(p.avgSpeedKn).toFixed(1)} kn`],
          ]),
        )
        .addTo(map)
    })
    for (const id of ["route-points-hit", "route-gaps-hit", "route-loitering"]) {
      map.on("mouseleave", id, () => hover.remove())
    }
    mapRef.current = map
    const ro = new ResizeObserver(() => map.resize())
    ro.observe(el.current)
    return () => {
      ro.disconnect()
      markers.current.forEach((m) => m.remove())
      map.remove()
      mapRef.current = null
    }
  }, [])

  React.useEffect(() => {
    const map = mapRef.current
    if (!map || !loaded) return
    applyBaseTheme(map, theme)
    applyRouteTheme(map, theme)
    markers.current.forEach((m) => {
      m.getElement().style.setProperty("--port", MAP_COLORS[theme].port)
    })
  }, [theme, loaded])

  React.useEffect(() => {
    const map = mapRef.current
    if (!map || !loaded) return
    markers.current.forEach((m) => m.remove())
    markers.current = []
    const geo = route ? routeGeo(route) : null
    ;(map.getSource("route-segments") as GeoJSONSource).setData(geo?.segments ?? EMPTY)
    ;(map.getSource("route-points") as GeoJSONSource).setData(geo?.points ?? EMPTY)
    ;(map.getSource("route-gaps") as GeoJSONSource).setData(geo?.gaps ?? EMPTY)
    ;(map.getSource("route-loitering") as GeoJSONSource).setData(geo?.loitering ?? EMPTY)
    if (!route || !geo) return

    for (const group of groupCalls(route.portCalls)) {
      const first = group.calls[0]
      const node = document.createElement("div")
      node.className = "port-marker"
      node.style.setProperty("--port", MAP_COLORS[themeRef.current].port)
      const dot = document.createElement("span")
      dot.className = "port-dot"
      const label = document.createElement("span")
      label.className = "port-label"
      label.textContent = `${numbers(group.indexes)} · ${portLabel(first)}`
      node.append(dot, label)
      node.setAttribute("role", "button")
      node.setAttribute("aria-label", `Port ${group.calls.length > 1 ? "calls" : "call"} ${numbers(group.indexes)}: ${portLabel(first)}`)
      const rows: [string, string][] = group.calls.flatMap((c, k) => {
        const n = group.indexes[k]
        return [
          [`${n}. Arrived`, fmtDateTime(c.arrival)],
          [`${n}. Left`, `${fmtDateTime(c.departure)} (${fmtHours(c.hoursInPort)})`],
        ] as [string, string][]
      })
      const popup = new Popup({ offset: 12, className: "map-tip", maxWidth: "22rem" }).setDOMContent(
        popupBody(group.calls.length > 1 ? `${portLabel(first)}: ${group.calls.length} calls` : `${group.indexes[0]}. ${portLabel(first)}`, rows),
      )
      markers.current.push(
        new Marker({ element: node, anchor: "left", offset: [-6, 0] }).setLngLat([first.lon, first.lat]).setPopup(popup).addTo(map),
      )
    }
    if (geo.bounds) {
      const narrow = (el.current?.clientWidth ?? 800) < 600
      // Leave room for port labels (to the right of their dots) and, on wide screens, the legend.
      const padding = narrow
        ? { top: 50, bottom: 30, left: 25, right: 150 }
        : { top: 60, bottom: 150, left: 50, right: 200 }
      map.fitBounds(geo.bounds, { padding, maxZoom: 5, duration: 600 })
    }
  }, [route, loaded])

  return <div ref={el} className="map" role="region" aria-label="Route map" />
}
