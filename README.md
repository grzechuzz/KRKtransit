# KRKtransit - mapa na żywo, statystyki i prognozy opóźnień pojazdów komunikacji miejskiej w Krakowie

[English](README_EN.md)

Platforma do śledzenia na żywo pojazdów komunikacji miejskiej (MPK, Mobilis) w Krakowie. Bazuje na danych udostępnianych przez Zarząd Transportu Publicznego (ZTP) zgodnie ze specyfikacją GTFS (Static & Realtime).

Prognozuje opóźnienia autobusów na pięciu najbliższych przystankach z wykorzystaniem uczenia maszynowego. Wytrenowany model obejmuje linie 139, 163, 179, 304 i 578. Pozostałe linie wykorzystują prognozę z TripUpdates udostępnianą przez ZTP.

Platforma umożliwia też identyfikację odcinków, na których powstają największe opóźnienia, oraz monitorowanie długofalowych trendów opóźnień dla każdej linii.

Strona: https://krktransit.pl/

Frontend: https://github.com/grzechuzz/KRKtransit_frontend

GTFS: https://gtfs.org/documentation/overview/

Dane ZTP: https://gtfs.ztp.krakow.pl/

<img width="1914" height="914" alt="image" src="https://github.com/user-attachments/assets/c6d80cb2-4ac5-47bc-9403-9773a51cf7ff" />
<img width="1326" height="708" alt="image" src="https://github.com/user-attachments/assets/3a66eb75-8cf7-466c-94ed-3c2c53ec2508" />
<img width="1284" height="842" alt="image" src="https://github.com/user-attachments/assets/ccafb1fc-b9cf-4fe7-90aa-17d472a60de4" />
<img width="1277" height="837" alt="image" src="https://github.com/user-attachments/assets/7e08d3fc-0a07-4d3a-a18b-5bb9f8f98848" />
<img width="1173" height="658" alt="image" src="https://github.com/user-attachments/assets/26d22b8d-7423-46f1-98ee-fb8d1b9ca7bf" />

## Architektura

System składa się z sześciu serwisów, z których każdy realizuje konkretny etap przepływu danych. Moduły serwisów nie importują się bezpośrednio nawzajem, są rozdzielone względem odpowiedzialności i komunikują się przez kontrakty gRPC oraz Redis Streams. Rozkłady jazdy i zdarzenia na przystankach są trzymane w bazie danych PostgreSQL, podzielonej na dwa schematy: `gtfs_schedule` i `stop_events`.

![Architektura](docs/architektura_black.png)

| Serwis | Rola |
|---|---|
| Schedule | Pobiera i ładuje dane GTFS Static (trasy, przystanki, rozkłady, kształty tras) dla MPK i Mobilis. Wykrywa zmiany w plikach poprzez hashowanie SHA-256. Przez gRPC udostępnia hash aktualnego rozkładu, dane kursów, kształty tras i trasy linii. |
| Realtime Ingestion | Pobiera VehiclePositions i TripUpdates, a następnie publikuje je w Redis Streams, osobno dla każdego źródła. |
| Stop Events | Czyta strumienie i wykrywa zdarzenia na przystankach trzema metodami (patrz niżej). Zapisuje je do bazy danych, liczy statystyki i cache'uje je w Redisie. Przez gRPC udostępnia statystyki (największe opóźnienia, opóźnienia na trasach, punktualność, trend, mapa opóźnień) oraz zdarzenia na przystankach dla linii. |
| Live Vehicles | Czyta strumienie i trzyma w pamięci aktualne pozycje pojazdów, ich postęp na kursie oraz prognozy ZTP. Przez gRPC udostępnia pozycje pojazdów i prognozy ZTP dla kursów. |
| Prediction | Serwis w Pythonie. Liczy prognozy modelu LightGBM na podstawie zdarzeń ze Stop Events. Przez gRPC udostępnia prognozy przyjazdów. |
| Public API | Udostępnia frontendowi REST API: pozycje na żywo, geometrię tras, najbliższe przystanki z prognozami, statystyki i mapę opóźnień. Łączy dane z pozostałych serwisów. |

## Detekcja zdarzeń na przystankach

| Metoda | Trigger | Źródło czasu |
|---|---|---|
| STOPPED_AT | Pojazd wysyła status STOPPED_AT | Timestamp GPS |
| SEQ_JUMP | Skok w sekwencji przystanków (pominięte przystanki) | Ostatnia prognoza z TripUpdates |
| TIMEOUT | Pojazd rozpoczął nowy kurs (zamykanie ostatniego przystanku poprzedniego) | Pierwsza prognoza z TripUpdates |

## Użyte technologie

- Java 25, Spring Boot 4
- Python 3.13, LightGBM
- gRPC
- PostgreSQL 17
- Redis 7 (Redis Streams + cache)
- Docker Compose
- GitHub Actions (CI/CD)

## Historia projektu

KRKtransit jest rozwijany od grudnia 2025 roku.
Pierwotna implementacja w języku Python jest dostępna
w [archiwalnym repozytorium](https://github.com/grzechuzz/KRK_TRANSIT).
