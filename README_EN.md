# KRKtransit - live vehicle tracking, delay statistics and predictions for public transport in Kraków

[Polski](README.md)

A platform for tracking public transport vehicles operated by MPK and Mobilis in Kraków in real time. It uses data provided by Kraków's Public Transport Authority (ZTP) in GTFS Static and GTFS Realtime formats.

It predicts bus delays at the next five stops using machine learning. The trained model covers routes 139, 163, 179, 304 and 578. Other routes use predictions from the TripUpdates feed provided by ZTP.

The platform also helps identify route segments where the largest delays accumulate and monitor long-term delay trends for each route.

Website: https://krktransit.pl/

Frontend: https://github.com/grzechuzz/KRKtransit_frontend

GTFS: https://gtfs.org/documentation/overview/

ZTP data: https://gtfs.ztp.krakow.pl/

<img width="1917" height="914" alt="image" src="https://github.com/user-attachments/assets/22b346e2-8dbd-4b91-b277-01ff756cc49d" />
<img width="1061" height="562" alt="image" src="https://github.com/user-attachments/assets/2e84c95c-a193-4775-8d39-da734e942154" />
<img width="1273" height="825" alt="image" src="https://github.com/user-attachments/assets/b44e6228-821e-4d22-9d6d-d4a76bab794a" />
<img width="1293" height="836" alt="image" src="https://github.com/user-attachments/assets/e4d2ecb6-3776-4df2-befd-0f1d80e4e0c9" />
<img width="1236" height="704" alt="image" src="https://github.com/user-attachments/assets/e630bae7-d3bb-4dd8-813e-b5d0473afc18" />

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
- GitHub Actions (CI/CD)

## Project History

KRKtransit has been in development since December 2025.
The original Python implementation is available in the
[archived repository](https://github.com/grzechuzz/KRK_TRANSIT).
