# Capstone Ship Routes

A research site that shows where a chosen ship sailed between two dates, adds a page per port, and compares how shipping routes shift around conflicts.

- `backend/`: Java 21 + Spring Boot 4 API. It fetches and caches data from the Global Fishing Watch (GFW) API and builds routes.
- `frontend/`: React 19 + TypeScript + Vite site with MapLibre and [ui-sdk](https://github.com/vercel-labs/ui). It calls only the Java API, never GFW directly.

## Status

| Phase | What it does | State |
| --- | --- | --- |
| 1 · Route viewer | Pick a ship and dates, see its daily track, port calls, AIS gaps and loitering | Built, awaiting review |
| 2 · Port page | Monthly arrivals, median stay, vessel mix, ships that called | Not started |
| 3 · Route changes across conflicts | Before/after comparison on affected corridors | Not started |

## Run locally

You need Java 21 and Node 22 (or 20.19+). Maven comes with the repository (`./mvnw`).

1. Copy `.env.example` to `.env` in the repository root and set `GFW_TOKEN` (the token in `Data/GFW_test/gfw_token.txt`). Write values without quotes.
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

`accuracyDeg` is 10 (default), 5, 2.5 or 1.25. Ranges are limited to `ROUTE_MAX_DAYS` (400).

The site supports deep links: `/?vessel=<id>&from=YYYY-MM-DD&to=YYYY-MM-DD` opens and builds that route (the phase 2 port page will link here).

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
