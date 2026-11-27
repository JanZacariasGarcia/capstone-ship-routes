import type { FeatureCollection, LineString } from "geojson"
import type { StyleSpecification } from "maplibre-gl"
import { feature } from "topojson-client"
import type { GeometryCollection, Topology } from "topojson-specification"
import land50 from "world-atlas/land-50m.json"

export type Theme = "light" | "dark"

/**
 * Map colours per theme. Route dates use one blue ramp (sequential, light to dark on a light
 * map, dark to light on a dark one); port calls, loitering and the route take the first three
 * categorical slots of the reference palette, validated together in both modes.
 */
export const MAP_COLORS = {
  light: {
    sea: "#eef3f8",
    land: "#dfe3e8",
    coast: "#c5ccd4",
    grid: "#cdd6e0",
    ramp: ["#86b6ef", "#3987e5", "#1c5cab", "#0d366b"],
    port: "#eb6834",
    loiter: "#1baf7a",
    gap: "#52514e",
    halo: "#fcfcfb",
  },
  dark: {
    sea: "#131b24",
    land: "#232c36",
    coast: "#36414d",
    grid: "#26313d",
    ramp: ["#184f95", "#2a78d6", "#6da7ec", "#cde2fb"],
    port: "#d95926",
    loiter: "#199e70",
    gap: "#c3c2b7",
    halo: "#1a1a19",
  },
} as const

/** The ramp as a MapLibre interpolate expression over a 0..1 property. */
export function rampExpression(theme: Theme, property: string) {
  const r = MAP_COLORS[theme].ramp
  return ["interpolate", ["linear"], ["get", property], 0, r[0], 1 / 3, r[1], 2 / 3, r[2], 1, r[3]] as unknown as string
}

export function rampCss(theme: Theme) {
  return `linear-gradient(90deg, ${MAP_COLORS[theme].ramp.join(", ")})`
}

let landCache: GeoJSON.FeatureCollection | GeoJSON.Feature | null = null

function land() {
  if (!landCache) {
    const topo = land50 as unknown as Topology<{ land: GeometryCollection }>
    landCache = feature(topo, topo.objects.land)
  }
  return landCache
}

/** 10° grid matching the tiles the API queries (longitude from -180, latitude from -85). */
function grid(): FeatureCollection<LineString> {
  const features: FeatureCollection<LineString>["features"] = []
  for (let lon = -180; lon <= 180; lon += 10) {
    features.push({ type: "Feature", properties: {}, geometry: { type: "LineString", coordinates: [[lon, -85], [lon, 85]] } })
  }
  for (let lat = -85; lat <= 85; lat += 10) {
    const coords: [number, number][] = []
    for (let lon = -180; lon <= 180; lon += 5) coords.push([lon, lat])
    features.push({ type: "Feature", properties: {}, geometry: { type: "LineString", coordinates: coords } })
  }
  return { type: "FeatureCollection", features }
}

/** A self-contained basemap: Natural Earth land and the tile grid. No tiles, no API key. */
export function baseStyle(theme: Theme): StyleSpecification {
  const c = MAP_COLORS[theme]
  return {
    version: 8,
    sources: {
      land: { type: "geojson", data: land() as GeoJSON.FeatureCollection, attribution: "Land: Natural Earth" },
      grid: { type: "geojson", data: grid() },
    },
    layers: [
      { id: "sea", type: "background", paint: { "background-color": c.sea } },
      { id: "land", type: "fill", source: "land", paint: { "fill-color": c.land } },
      { id: "coast", type: "line", source: "land", paint: { "line-color": c.coast, "line-width": 0.6 } },
      { id: "grid", type: "line", source: "grid", paint: { "line-color": c.grid, "line-width": 0.6 } },
    ],
  }
}

export function applyBaseTheme(map: import("maplibre-gl").Map, theme: Theme) {
  const c = MAP_COLORS[theme]
  map.setPaintProperty("sea", "background-color", c.sea)
  map.setPaintProperty("land", "fill-color", c.land)
  map.setPaintProperty("coast", "line-color", c.coast)
  map.setPaintProperty("grid", "line-color", c.grid)
}
