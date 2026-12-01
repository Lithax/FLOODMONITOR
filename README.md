# FloodMonitor (GK7.2 gRPC)

Flood early-warning system. The REST API from GK7.1 stays available, the same service layer is now also exposed through gRPC (unary + server streaming) and consumed by a Python CLI client.

| | |
|---|---|
| REST (JSON/XML), web UI | http://localhost:8000 (`/api/v1/...`, Swagger UI `/swagger-ui.html`, spec `/api-docs`) |
| gRPC | `localhost:9090` (reflection + health enabled) |
| Python client | `client-python/client.py` |

More documents: [cheatsheet.md](cheatsheet.md) (answers with sources), [implementation-log.md](implementation-log.md) (steps, problems, reflection), [prompts.md](prompts.md) (AI prompts).

## Build and test

```
./gradlew clean build
```

`.proto` files in `app/src/main/proto` are compiled to Java messages and gRPC stubs by the protobuf Gradle plugin as part of the build, nothing is generated or copied by hand. Gradle downloads the JDK 26 toolchain on its own (foojay). Runs 19 gRPC and 16 REST tests.

## Start the server

```
./gradlew bootRun
```

or `java -jar app/build/libs/app.jar` after a build. Configuration (`app/src/main/resources/application.yml`), all overridable by environment variable:

| Setting | Default | Env |
|---|---|---|
| gRPC address / port | `0.0.0.0` / `9090` | `GRPC_ADDRESS`, `GRPC_PORT` |
| HTTP port | `8000` | `SERVER_PORT` |
| Simulation interval (ms) | `10000` | `SIMULATION_INTERVAL` |
| Simulation on/off | `true` | `SIMULATION_ENABLED` |
| Measurement outdated after (ms) | `30000` | `SIMULATION_MAX_MEASUREMENT_AGE_MS` |
| Subscriber queue capacity | `64` | `GRPC_STREAMING_SUBSCRIBER_QUEUE_CAPACITY` |

## Start the client

Python 3.10+. The server does not have to run on the same machine.

```
cd client-python
python -m venv .venv
.venv/bin/pip install -r requirements.txt        # Windows: .venv\Scripts\pip
.venv/bin/python client.py stations              # Windows: .venv\Scripts\python
```

The Python stubs are generated from the same `.proto` on the first call (`generate_protos.py`), `client-python/generated/` is not committed.

```
client.py [--target localhost:9090] [--deadline 5.0] <command>

stations [--river R] [--active true|false] [--warning-level normal|warning|critical|unknown]
station <id>
latest <id>
measurements <id> [--from ISO] [--to ISO] [--limit N] [--warning-level L]
alerts [--river R] [--warning-level L]
subscribe <id> [--warning-level L] [--stream-deadline SECONDS]
interactive                      one channel, several commands
```

`--target` / `--deadline` can also be set with `FLOOD_MONITOR_GRPC_TARGET` / `FLOOD_MONITOR_DEADLINE`. The client talks to the gRPC server directly, it never uses REST.

## Architecture

| Responsibility | Where |
|---|---|
| Domain model | `domain/` (`Station`, `Location`, `Measurement`, `WarningLevel`, `StationStatus`), no protobuf imports |
| Repository | `repository/` (`ConcurrentHashMap` + snapshots, safe for scheduler and request threads) |
| Service | `service/StationService` (simulation, warning calculation, filtering), `MeasurementPublisher` (new measurement -> listeners) |
| gRPC contract | `app/src/main/proto/flood_monitor.proto`, package `floodmonitor.v1` |
| Mapper | `grpc/GrpcMapper` |
| gRPC implementation | `grpc/FloodMonitorGrpcService` (delegates to `StationService`), `grpc/MeasurementStreamRegistry` |
| Error handling | `except/GrpcExceptionAdvice` (gRPC), `except/GlobalExceptionHandler` (REST) |
| REST | `rest/`, same `StationService` and repositories |
| Client | `client-python/` |

There is exactly one simulator (`@Scheduled` in `StationService`). Every stored measurement goes through `MeasurementPublisher`, so any number of subscriptions observe the same generation and a subscription never starts a simulator.

### Mapping and enum conventions

- Proto enums are prefixed and have an explicit `_UNSPECIFIED = 0`. `WARNING_LEVEL_UNKNOWN` is a domain state (no recent valid measurement), `_UNSPECIFIED` means "not supplied".
- `UNSPECIFIED`/unrecognized values in a filter are rejected with `INVALID_ARGUMENT`, they never map to a domain value.
- Domain station ids are numbers, on the wire they are strings (`"0"`). A non-numeric id is `NOT_FOUND`, a blank id is `INVALID_ARGUMENT`.
- `Instant` <-> `google.protobuf.Timestamp` keeps nanoseconds.
- `Station.current_warning_level` is the effective level (`UNKNOWN` when outdated). Stored measurements are never `UNKNOWN`.
- Field names are `snake_case` in the proto (`grpcurl` prints them, with `-proto` it prints camelCase).

## Simulation and warning rules

Every interval (default 10 s) each station that is active and not `OFFLINE` gets a new measurement, derived from the previous one:

- first value: water level near `normalWaterLevel` (+-5), rainfall 0, battery 93-100 %
- `rainfall` = previous + random step (-2.0 .. +2.5), never below 0
- `waterLevel` = previous + 0.4 x previous rainfall - 0.05 x (previous level - normal level) + noise (+-1), never below 0
- `flowRate` = waterLevel x 2.5
- `batteryLevel` = previous - 0.01 .. 0.05, kept in 0..100; `<= 15` -> `MAINTENANCE`, `<= 0` -> `OFFLINE`

Warning level (always calculated on the server, clients cannot override it):

| Water level | Level |
|---|---|
| below warning threshold | `NORMAL` |
| `>=` warning, below critical threshold | `WARNING` |
| `>=` critical threshold | `CRITICAL` |
| no measurement, older than `max-measurement-age-ms` (30 s = 3 intervals), negative or not finite | `UNKNOWN` |

There are no rules on precipitation or rate of increase. An alert is the latest measurement of a station whose effective level is `WARNING` or `CRITICAL` and which is not outdated.

## gRPC API

| RPC | Type | Filters / fields |
|---|---|---|
| `ListStations` | unary | `river`, `is_active`, `warning_level` |
| `GetStation` | unary | `station_id` |
| `GetLatestMeasurement` | unary | `station_id` |
| `ListMeasurements` | unary | `station_id`, `from`, `to`, `limit`, `warning_level` |
| `ListAlerts` | unary | `river`, `warning_level` |
| `SubscribeMeasurements` | server streaming | `station_id`, `warning_level` |

All filters are proto3 `optional`, so an omitted `is_active` differs from `is_active = false`. `ListMeasurements` returns the newest `limit` measurements in ascending order (default 100, allowed 1..1000, `from`/`to` inclusive).

| Situation | Status |
|---|---|
| OK | `OK` |
| blank station id, `from` after `to`, bad limit, blank river, `UNSPECIFIED` level | `INVALID_ARGUMENT` |
| unknown station, no measurement yet | `NOT_FOUND` |
| deadline passed / client cancelled | `DEADLINE_EXCEEDED` / `CANCELLED` (client side) |
| server not reachable, server shutting down | `UNAVAILABLE` |
| subscriber too slow | `RESOURCE_EXHAUSTED` |
| anything unexpected | `INTERNAL` (details only in the server log) |

Exceptions are mapped in one place (`GrpcExceptionAdvice`), descriptions never contain stack traces.

### Inspection with grpcurl

```
grpcurl -plaintext localhost:9090 list
grpcurl -plaintext localhost:9090 describe floodmonitor.v1.FloodMonitorService
grpcurl -plaintext -d '{"station_id": "0"}' localhost:9090 floodmonitor.v1.FloodMonitorService/GetStation
grpcurl -plaintext -d '{"is_active": false}' localhost:9090 floodmonitor.v1.FloodMonitorService/ListStations
grpcurl -plaintext -max-time 3 -d '{"station_id": "0"}' localhost:9090 floodmonitor.v1.FloodMonitorService/SubscribeMeasurements
grpcurl -plaintext -proto app/src/main/proto/flood_monitor.proto -d '{"station_id": "1"}' localhost:9090 floodmonitor.v1.FloodMonitorService/GetStation
```

`{}` returns all stations, `{"is_active": false}` none (explicit false is a real filter).

## Console transcripts

Unary calls and errors:

```
$ python client-python/client.py stations --river donau
[0] A2-Wien (Donau) | active=True | status=ONLINE | warning=NORMAL | loc=(48.2082, 16.3738) | thresholds=(230.0/300.0/400.0 cm)
$ python client-python/client.py latest 0
station=0 | time=2026-12-01T08:43:10.762523606Z | water=240.4 cm | flow=601.0 m3/s | rain=1.7 mm/h | temp=16.0 C | battery=93.2% | status=ONLINE | warning=NORMAL
$ python client-python/client.py station 99
Error [NOT_FOUND]: Station with id 99 not found
$ python client-python/client.py measurements 0 --limit 0
Error [INVALID_ARGUMENT]: limit must be between 1 and 1000
$ python client-python/client.py --deadline 0.001 stations
Error [DEADLINE_EXCEEDED]: Request timed out (Deadline Exceeded)
$ python client-python/client.py --target localhost:9999 stations
Error [UNAVAILABLE]: Could not reach server (failed to connect to all addresses; ...)
```

Live subscription, ended with `Ctrl+C` (the server keeps running):

```
$ python client-python/client.py subscribe 0
Subscribed to station 0 (Ctrl+C to cancel)...
station=0 | time=2026-12-01T08:43:18.815704209Z | water=253.1 cm | flow=632.7 m3/s | rain=4.5 mm/h | temp=16.0 C | battery=92.7% | status=ONLINE | warning=NORMAL
station=0 | time=2026-12-01T08:43:19.316308347Z | water=254.7 cm | flow=636.7 m3/s | rain=2.8 mm/h | temp=16.1 C | battery=92.7% | status=ONLINE | warning=NORMAL
^CSubscription cancelled.
```

(The simulation interval was set to 500 ms for these runs.)

## Deadlines, cancellation, cleanup

- **Client:** every unary call has a finite deadline (`--deadline`, default 5 s). `subscribe` runs on a `grpc.aio` channel and ends with `Ctrl+C` (cancels the call) or after `--stream-deadline` seconds. One channel is created per process and reused (also in `interactive`), it is closed on exit.
- **Server:** a subscription is registered before the first message and only gets measurements stored afterwards, nothing is replayed. Client cancel and deadline expiry both fire the cancel handler, which removes the subscription and clears its queue. On server shutdown open streams end with `UNAVAILABLE`. A subscription has no natural end, so it terminates either by client cancel/deadline or with exactly one `onError` (shutdown, slow client, internal failure); writes per observer are serialized and nothing is sent after that.
- **Slow clients:** each subscriber has a bounded queue (default 64) that is only drained while the HTTP/2 stream is ready (`isReady`). When the queue is full the subscription ends with `RESOURCE_EXHAUSTED` and is removed, so memory per client is bounded.
- If a station goes inactive or `OFFLINE` the stream just stays open without messages until generation resumes.

## Backward-compatible contract change

Adding a field with a new, never used field number (e.g. `string description = 11;` in `Station`) is backward compatible: old clients ignore it, new clients see the default when talking to an old server. Numbers must never be changed or reused, removed fields get `reserved`. `protobufPreservesBackwardCompatibilityWithUnknownAdditiveField` demonstrates it: a `Station` with an extra field `#99` on the wire is parsed by the current schema, known fields are intact and the extra field is kept as unknown field.

## REST vs gRPC (in this project)

| | REST (GK7.1) | gRPC (GK7.2) |
|---|---|---|
| Contract | OpenAPI generated from annotations | `.proto`, stubs generated for Java and Python |
| Payload | JSON / XML text, content negotiation | binary protobuf |
| Transport | HTTP/1.1, one request per resource URL | HTTP/2, multiplexed streams |
| Errors | HTTP status + `ErrorResponse` body | gRPC status code + description |
| Live data | polling (the web UI refreshes every few seconds) | server streaming, pushed when stored |
| Browser | works with `fetch`/`curl` | needs gRPC-Web or a proxy, browser JS exposes no HTTP/2 framing or trailers |
| Tooling | `curl`, Swagger UI | `grpcurl`, reflection |

Both use the same `StationService`, repositories and warning rules, only the transport differs. gRPC fits typed service-to-service calls and streaming, REST fits browsers, caching and public APIs. It is not automatically faster: for small responses on a local network the difference is small, it depends on payload size, number of calls and connection reuse (see cheatsheet question 13).

## Tests

`FloodMonitorGrpcTest` starts an in-process server and channel and calls the generated stubs, with a fixed clock and a controllable simulator (`// 1` .. `// 15` match the assignment list). Also covers alerts, invalid enum filters, slow-client `RESOURCE_EXHAUSTED`, simulator stop rules and the contract test above. `StationApiTest` covers the REST API.

```
./gradlew test
```
