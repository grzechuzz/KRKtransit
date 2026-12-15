# KRKtransit - live vehicle tracking, delay statistics and predictions for public transport in Kraków

[Polski](README.md)

A platform for tracking public transport vehicles operated by MPK and Mobilis in Kraków in real time. It uses data provided by Kraków's Public Transport Authority (ZTP) in GTFS Static and GTFS Realtime formats.

It predicts bus delays at the next five stops using a LightGBM machine learning model. The model covers routes 139, 163, 179, 304 and 578. Other routes use predictions from the TripUpdates feed provided by ZTP.

The platform also helps identify route segments where the largest delays accumulate and monitor long-term delay trends for each route.

To avoid distorting results with unrealistic delays, statistics exclude the first and last stop of each trip.

Website: https://krktransit.pl/

Frontend: https://github.com/grzechuzz/KRKtransit_frontend

GTFS: https://gtfs.org/documentation/overview/

ZTP data: https://gtfs.ztp.krakow.pl/

<img width="1905" height="908" alt="Application screenshot" src="https://github.com/user-attachments/assets/f7822b14-be2e-4658-b377-f10e1a21ea6f" />
<img width="1909" height="903" alt="Application screenshot" src="https://github.com/user-attachments/assets/cb880699-c1ce-4833-b419-9f95bf2d5027" />
<img width="1898" height="907" alt="Application screenshot" src="https://github.com/user-attachments/assets/33f73609-59e4-43f3-95a2-4355c414c0a3" />
<img width="1908" height="898" alt="Application screenshot" src="https://github.com/user-attachments/assets/a01c7ed6-bae7-478d-a6a9-419f720a1738" />

## Architecture

The system consists of six services, each responsible for a specific stage of the data flow. Service modules do not import each other directly; they have separate responsibilities and communicate through gRPC contracts and Redis Streams. Timetables and stop events are stored in PostgreSQL under two schemas: `gtfs_schedule` and `stop_events`.

![Architecture](docs/architektura_black.png)

| Service | Role |
|---|---|
| Schedule | Downloads and loads GTFS Static data (routes, stops, timetables and route shapes) for MPK and Mobilis. Detects feed changes using SHA-256 hashes. Exposes the current timetable hash, trip data, shapes and route paths over gRPC. |
| Realtime Ingestion | Fetches VehiclePositions and TripUpdates feeds and publishes them to separate Redis Streams for each data source. |
| Stop Events | Reads the streams and detects stop events using three methods (see below). Stores events in PostgreSQL, calculates statistics and caches them in Redis. Exposes statistics (largest delays, delays by route, punctuality, trends and a delay map) and stop events by route over gRPC. |
| Live Vehicles | Reads the streams and keeps current vehicle positions, trip progress and ZTP predictions in memory. Exposes vehicle positions and ZTP predictions for trips over gRPC. |
| Prediction | A Python service that generates LightGBM predictions based on data from Stop Events. Exposes arrival predictions over gRPC. |
| Public API | Provides REST endpoints for the frontend: live vehicle positions, route geometry, upcoming stops with predictions, statistics and a delay map. Combines data from the other services. |

## Stop Event Detection

| Method | Trigger | Time source |
|---|---|---|
| STOPPED_AT | Vehicle reports STOPPED_AT status | GPS timestamp |
| SEQ_JUMP | Stop sequence jump (skipped stops) | Most recent TripUpdates prediction |
| TIMEOUT | Vehicle starts a new trip, closing the last stop of the previous trip | First TripUpdates prediction |

## Tech Stack

- Java 25, Spring Boot 4
- Python 3.13, LightGBM
- gRPC
- PostgreSQL 17
- Redis 7 (Redis Streams + cache)
- Docker Compose
- GitHub Actions (CI)
