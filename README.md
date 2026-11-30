# Capstone Ship Routes

A research site that shows where a chosen ship sailed between two dates, adds a page per port, and compares how shipping routes shift around conflicts.

- `backend/`: Java 21 + Spring Boot 4 API. It fetches and caches data from the Global Fishing Watch (GFW) API and builds routes.
- `frontend/`: React 19 + TypeScript + Vite site with MapLibre and [ui-sdk](https://github.com/vercel-labs/ui), light theme only. It calls only the Java API, never GFW directly.

## Screenshots

**Route viewer:** Ever Given, 6 Aug – 6 Sep 2025, Telok Ramunia to Piraeus round the Cape of Good Hope. Each dot is one day, coloured by date.

![Route viewer showing Ever Given's 2025 voyage round the Cape](docs/screenshots/route-viewer.png)

**Port page:** Odesa + Chornomorsk from 2012 to today. Arrivals drop from 155 in February 2022 to 4 in March after the full-scale invasion (2), recover under the grain corridor, and from November 2024 the hatched band marks months where ships stopped broadcasting AIS while the port kept working.

![Port page for Odesa + Chornomorsk with monthly charts and conflict events](docs/screenshots/port-page.png)

## Status

| Phase | What it does | State |
| --- | --- | --- |
| 1 · Route viewer | Pick a ship and dates, see its daily track, port calls, AIS gaps and loitering | Done |
| 2 · Port page | Monthly arrivals, vessels, vessel-hours and median stay with conflict events; vessel mix; ships in port each month | Built, awaiting review |
| 3 · Route changes across conflicts | Before/after comparison on affected corridors | Not started |

## Run locally

You need Java 21 and Node 22 (or 20.19+). Maven comes with the repository (`./mvnw`).

1. Copy `.env.example` to `.env` in the repository root and set `GFW_TOKEN` (the token in `Data/GFW_test/gfw_token.txt`) and `GFW_DATA_DIR` (the full path of `Data/GFW_test/output`; the port page needs it). Write values without quotes.
2. Start the API (port 8080):

   ```bash
   cd backend
   ./mvnw spring-boot:run
   ```

3. In a second terminal, start the site (port 5173):

   ```bash
   cd frontend
   npm ci
   npm run dev
   ```

4. Open http://localhost:5173.

The API reads `.env` from the repository root or from `backend/`; the site reads `VITE_API_URL` from the repository-root `.env`. Every setting is listed in `.env.example`.

### Checks

```bash
cd backend && ./mvnw test                # backend tests (no network needed)
GFW_DATA_DIR=".../Data/GFW_test/output" ./mvnw test -Dtest=SeedParityTest   # port numbers vs the Python CSVs
cd frontend && npm run typecheck && npm test && npm run build   # build output in frontend/dist
docker build -t ship-routes-api backend  # optional: the container Render will run later
```

## API

| Endpoint | Returns |
| --- | --- |
| `GET /api/health` | `ok`, for wake-up checks once the API runs on Render |
| `GET /api/vessels/search?q=` | Up to 10 identities: id, name, flag, type, IMO, MMSI, active years |
| `GET /api/vessels/{id}` | One identity |
| `POST /api/routes` with `{vesselId, from, to, accuracyDeg?}` | A job id; the route builds in the background (202) |
| `GET /api/routes/{jobId}` | Status and progress, and when done the route: daily points, port calls, gaps, loitering, legs, Asia–Europe voyages |
| `GET /api/ports` | The four ports: id, name, country, box, conflict events |
| `GET /api/ports/{id}/monthly` | Per month: arrivals, cargo arrivals, median stay, unique vessels, cargo vessels, vessel-hours, no-AIS and no-data flags; vessel mix by year; data-through date |
| `GET /api/ports/{id}/calls?from=&to=` | Merged stays overlapping the range, one row per ship visit |

`accuracyDeg` is 10 (default), 5, 2.5 or 1.25. Ranges are limited to `ROUTE_MAX_DAYS` (400).

The site supports deep links: `/?vessel=<id>&from=YYYY-MM-DD&to=YYYY-MM-DD` opens and builds that route (the port page links each ship here), and `/?view=ports&port=<id>&month=YYYY-MM&year=YYYY` opens a port.

## The port page

Ports: Odesa + Chornomorsk, Hodeidah and Port Sudan, with the boxes from `AREAS` in `gfw_api_test.py` and the conflict dates from `EVENTS` in `analyse_gfw.py`, plus **Bandar Abbas (Shahid Rajaee)** for the 2026 US–Iran conflict (box 55.95–56.40°E, 26.95–27.20°N; events: US strikes on Iran's nuclear sites 22 Jun 2025, US–Israeli strikes from 28 Feb 2026, US blockade of Iranian ports 13 Apr – 18 Jun 2026 and again from 14 Jul 2026). Its downloads (`events_port_visits_bandar_abbas_2012_2026.json`, `presence_bandar_abbas_<year>.json`) were fetched with the same calls as the Python script and keep only the fields the app and `analyse_gfw.py` read.

The charts show 2012 to today or the last three years ("Last 3 years" separates events that fall months apart).

- **Data:** the downloads in `GFW_DATA_DIR` load first, so the page works without calling GFW. Months from the last downloaded one to today are fetched from GFW in the background (same boxes and calls as the Python script) and cached per port and month; the page says when it is doing so.
- **Arrivals** are merged stays: port visits with confidence ≥ 3, and a ship's visits less than 24 h apart count as one. Median stay uses the merged stays.
- **Checked against the Python analysis:** before merging, every month matches `gfw_portvisits_month.csv` (arrivals, cargo arrivals, median stay; 529 months) and presence matches `gfw_area_month_panel.csv` (vessels, vessel-hours, cargo vessels; 688 months). `SeedParityTest` runs this when `GFW_DATA_DIR` is set.
- **No AIS:** a month whose vessel-hours fall below 2% of the median of the previous 24 normal months (for ports with at least 1,000 vessel-hours a month) is hatched as "no AIS", not drawn as zero. This flags Odesa from Nov 2024 but not the real collapse of Mar–Jul 2022.
- **Not downloaded:** presence years missing from the downloads (Hodeidah 2016, Port Sudan 2013) show as a grey band on the presence charts.

## How a route is built

GFW has no public track endpoint (`/v3/vessels/{id}/tracks` refuses public tokens), so the route is stitched together from:

1. **Known positions:** the ship's port visits (confidence ≥ 3, same-port visits under 24 h apart merged), AIS gaps (where the ship went dark and reappeared) and loitering events.
2. **Daily presence in 10° tiles:** `POST /v3/4wings/report` on `public-global-presence` (daily, grouped by vessel, spatially aggregated) for one tile and one calendar month, filtered to the ship. Starting from the tile of the nearest known position, the builder tries neighbouring tiles closest to the direction of the next known position first, edge neighbours before corners, widening a ring at a time. A day seen for under 20 hours gets up to three more neighbours checked, since the ship probably crossed into one.
3. **Placement:** each day sits at the hours-weighted centre of the tiles it was seen in. Positions are only good to the tile size, and the map says so.
4. **Optional refinement:** each hit tile is split into quarters down to 1.25°. The fourth quarter is inferred from the hours left over, saving a call.

Tile grid: longitude from −180, latitude from −85 in 10° steps, as in `Data/Route_Port_Test/data.py`. Tiles that are all land (53 of 612, from Natural Earth) are never queried.

### Caching

Everything lives under `CACHE_DIR` (default `backend/cache/`, git-ignored), gzipped, behind the `Cache` interface so a database can replace it at deployment:

- `presence/`: one file per tile-month with every vessel's daily rows, so other ships and overlapping ranges reuse it
- `events/`: a ship's port visits, gaps and loitering per range
- `routes/`: finished routes, so asking again makes no GFW calls
- `search/`, `vessel/`: search results and identities (one day)

Months and routes that end within the last 10 days expire after 12 hours, since GFW is still filling them in.

### GFW rules the code follows

- A browser-like `User-Agent` (Cloudflare rejects default agents with "error code: 1010").
- **One report at a time.** A public token may run only one `4wings/report` at once; a second gets HTTP 429 "not currently enabled to perform more than one concurrent report". All report calls queue behind one permit, so parallel route builds wait their turn instead of failing.
- Events are paged with `nextOffset` until it is null.
- Limits from the response headers: 50,000 requests a day, 1,500,000 a month.

## Data and licence

Vessel data comes from [Global Fishing Watch](https://globalfishingwatch.org), licensed CC BY-NC 4.0, and the GFW API is for non-commercial use only; every page credits GFW. This repository is private. The GFW token, `.env`, the cache and any downloaded GFW JSON must never be committed; the app reads the downloaded data from `Data/` by path (`GFW_DATA_DIR`, from phase 2). Land shapes: Natural Earth (public domain), via `world-atlas`.
