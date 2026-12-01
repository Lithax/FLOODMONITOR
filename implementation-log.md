# Implementation Log & Reflection (GK7.2 FloodMonitor gRPC)

## Step-by-Step Implementation Log

1. **Gradle & Protobuf Build Integration (`app/build.gradle.kts`, `gradle.properties`)**
   - Added `com.google.protobuf` plugin (`0.10.1`), `spring-boot-starter-grpc-server`, `io.grpc:grpc-protobuf`, `io.grpc:grpc-stub`, `protobuf-java-util`, and `spring-boot-starter-grpc-server-test`.
   - **Problem 1**: Spring Boot 4.1.1's `ProtobufPluginAction` automatically attaches the `grpc` plugin option (`@generated=omit`) to `generateProtoTasks`, so calling `it.plugins { create("grpc") }` manually caused `Cannot add a PluginOptions with name 'grpc' as a PluginOptions with that name already exists`.
     - **Fix**: Configured `protoc` and `plugins { create("grpc") }` versions from `dependencyManagement.importedProperties` and removed the duplicate `generateProtoTasks` registration.
   - **Problem 2**: `org.gradle.configuration-cache=true` in `gradle.properties` failed on `GenerateProtoTask` (`protobuf-gradle-plugin` 0.10.1 accesses `Project` / `SourceDirectorySet` during execution).
     - **Fix**: Disabled configuration cache in `gradle.properties` so `./gradlew clean build` succeeds cleanly on any checkout.

2. **Service Contract (`app/src/main/proto/flood_monitor.proto`)**
   - Defined `floodmonitor.v1` contract with `WarningLevel` (`_UNSPECIFIED = 0`, `_UNKNOWN = 4`), `StationStatus`, `Location`, `Station`, `Measurement`, `Alert`, and all 6 required RPCs.
   - Used `proto3` `optional` fields on `ListStationsRequest`, `ListMeasurementsRequest`, `ListAlertsRequest`, and `SubscribeMeasurementsRequest` so omitted filters (`is_active`, `limit`, `warning_level`, `river`) are distinguishable from default values (`false`, `0`, `UNSPECIFIED`).

3. **Architecture Refactor (`domain/`, `repository/`, `service/`, `rest/`)**
   - Extracted `Location`, `Station`, `Measurement`, `StationStatus`, and `WarningLevel` into `tgm.mbaumgartner.domain` without any protobuf dependencies.
   - Extracted `StationRepository` and `MeasurementRepository` (`ConcurrentHashMap` + synchronized snapshots) so scheduler and request threads safely share state across REST and gRPC.
   - Added `MeasurementPublisher` (`InMemoryMeasurementPublisher` using `CopyOnWriteArraySet`) and injectable `java.time.Clock` + configurable `simulation.max-measurement-age-ms` (default `30000` ms) to `StationService`.
   - **Fixed bugs in the reused simulator**:
     - Initial battery expression `100.0 - Math.random() > 0.7` always evaluated to true and generated `0..7%`, immediately putting every station in `MAINTENANCE`. Changed to `Random.nextDouble(93.0, 100.0)`.
     - `OFFLINE` (`<= 0%`) was overwritten by `MAINTENANCE` (`<= 15%`) right below it. Replaced with a mutually exclusive `when` expression and persisted status changes on the station.
     - Unified initial and subsequent discharge formula to `newWaterLevel * 2.5`.
     - Replaced `Instant.now()` with injectable `Clock`, separated `@Scheduled` trigger from `generateMeasurements(now)` for deterministic tests, and implemented `effectiveWarningLevel` returning `UNKNOWN` when measurements are missing or outdated.

4. **gRPC Mapper, Error Advice, Service, and Streaming (`grpc/`, `except/`)**
   - Implemented explicit conversions in `GrpcMapper` preserving nanosecond `Instant` precision and mapping `UNSPECIFIED`/`UNRECOGNIZED` filters to `IllegalArgumentException`.
   - Implemented `@GrpcAdvice` (`GrpcExceptionAdvice`) to map exceptions centrally to `INVALID_ARGUMENT`, `NOT_FOUND`, `UNAVAILABLE`, `PERMISSION_DENIED`, and `INTERNAL` (logging unexpected failures server-side without leaking stack traces).
   - Implemented `MeasurementStreamRegistry` with per-subscriber bounded `ArrayBlockingQueue` (default capacity `64`), serialized `StreamObserver` writes, HTTP/2 backpressure awareness (`observer.isReady` + `setOnReadyHandler`), immediate `RESOURCE_EXHAUSTED` termination for slow clients, and cleanup via `setOnCancelHandler`.
   - Implemented `FloodMonitorGrpcService` delegating all business logic to `StationService`.

5. **Python CLI Client (`client-python/`)**
   - Added `requirements.txt`, `generate_protos.py`, and `client.py`.
   - **Problem 3**: `grpc_tools.protoc` could not find `google/protobuf/timestamp.proto` without explicitly passing `grpc_tools/_proto` as `-I`. Added `Path(grpc_tools.__file__).resolve().parent / "_proto"` to `generate_protos.py`.
   - Implemented unary subcommands (`stations`, `station`, `latest`, `measurements`, `alerts`) with a reused blocking channel + finite deadline and `subscribe` with a reused `grpc.aio` async channel + `Ctrl+C` cancellation and interactive REPL support.

6. **Automated Tests (`app/src/test/kotlin/tgm/mbaumgartner/`)**
   - **Problem 4**: Existing `StationApiTest` still targeted `/stations` after the REST controllers moved to `/api/v1/stations`. Updated paths in `StationApiTest` and verified all 16 REST tests pass.
   - **Problem 5**: On Java 26/27, Kotlin `@Value` constructor parameters without `@param:` generated field-injection warnings on `final` fields; switched to `@param:Value`.
   - Added 19 in-process gRPC integration tests in `FloodMonitorGrpcTest` covering all 15 mandatory test scenarios plus alerts, invalid enum filters, slow-client `RESOURCE_EXHAUSTED`, simulator stop rules, and backward-compatible proto decoding.

7. **Live Verification (`curl`, `grpcurl`, Python client against the built `app.jar`)**
   - Started the jar from a clean checkout (no `build/`, no `client-python/generated/`) and ran REST calls with `curl` (JSON, XML, 404, 400, 406), all six RPCs through the Python client and `grpcurl` (reflection and `-proto`), error statuses, a 1 ms deadline, an unreachable target, two parallel subscribers, `Ctrl+C` cancellation and `--stream-deadline`.
   - **Problem 6**: On a clean checkout the first `client.py` call crashed with an `ImportError` right after generating the stubs, because Python had cached that the `generated` package did not exist yet.
     - **Fix**: `importlib.invalidate_caches()` after `protoc` in `client.py`.
   - **Problem 7**: Stopping the server with an open subscription took ~30 s. `MeasurementStreamRegistry.shutdown()` ran as `@PreDestroy`, which is after the gRPC server's shutdown grace period, so the open stream held it up.
     - **Fix**: `@EventListener(ContextClosedEvent)` instead of `@PreDestroy`, so open streams get `UNAVAILABLE` immediately and the server stops at once.

## Brief Reflection

Separating domain classes, thread-safe repositories, and a domain-level `MeasurementPublisher` from the transport layers (`rest/` and `grpc/`) made it straightforward to keep the existing REST UI and API running alongside gRPC without duplicating any filtering, simulation, or warning-level rules. The trickiest parts were Spring Boot 4.1's built-in `ProtobufPluginAction` interaction with `protobuf-gradle-plugin` (resolved by inspecting the Boot Gradle plugin bytecode), and handling slow gRPC streaming clients properly with `isReady` backpressure and bounded queues so `onNext()` never buffers unboundedly in Netty.
