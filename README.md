# Capstone Ship Routes

A research site that shows where a chosen ship sailed between two dates, adds a page per port, and compares how shipping routes shift around conflicts.

- `backend/`: Java 21 + Spring Boot API. Fetches and caches data from the Global Fishing Watch (GFW) API.
- `frontend/`: React + TypeScript + Vite site. It calls only the Java API, never GFW directly.

## Status

| Phase | What it does | State |
| --- | --- | --- |
| 1 · Route viewer | Pick a ship and dates, see its track, port calls and AIS gaps | In progress |
| 2 · Port page | Monthly arrivals, median stay, vessel mix, ships that called | Not started |
| 3 · Route changes across conflicts | Before/after comparison on affected corridors | Not started |

## Run locally

Commands are added here as phase 1 lands. You will need Java 21, Node 20+ and a `.env` copied from `.env.example`.

## Data and licence

Vessel data comes from [Global Fishing Watch](https://globalfishingwatch.org), licensed CC BY-NC 4.0, and the GFW API is for non-commercial use only. This repository is private. The GFW token, `.env`, the cache and any downloaded GFW JSON must never be committed.
