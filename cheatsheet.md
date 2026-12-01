# gRPC Cheatsheet (FloodMonitor GK7.2)

## 1. What is gRPC, and how does its communication model differ from the REST interface in the previous exercise?

gRPC is an open-source, contract-first Remote Procedure Call (RPC) framework built on HTTP/2 and Protocol Buffers. Instead of addressing resource URIs with HTTP verbs (`GET /api/v1/stations/0`) and negotiating JSON/XML payloads via `Accept` headers as in REST, a gRPC client invokes typed service methods (`GetStation`, `SubscribeMeasurements`) on a generated stub as if calling local functions. The contract (`flood_monitor.proto`) strictly defines methods, request/response schemas, and streaming modes across languages (Kotlin/Java server, Python client).

Sources: [gRPC Introduction](https://grpc.io/docs/what-is-grpc/introduction/), [Core Concepts](https://grpc.io/docs/what-is-grpc/core-concepts/), [Fielding REST Dissertation Ch. 5](https://ics.uci.edu/~fielding/pubs/dissertation/rest_arch_style.htm)

## 2. What role does HTTP/2 play in gRPC?

HTTP/2 is gRPC's transport layer and provides:
- **Multiplexing**: multiple concurrent RPCs and streams share a single TCP connection without HTTP/1.1 head-of-line blocking at the HTTP layer.
- **Bidirectional framing & streaming**: `DATA` and `HEADERS` frames carry length-prefixed gRPC messages in either direction, enabling server/client/bidirectional streaming.
- **Header compression (HPACK)** and **per-stream flow control** (`WINDOW_UPDATE`), which signals backpressure (`isReady` on `ServerCallStreamObserver`) to prevent fast producers from overwhelming slow receivers.
- **Trailers**: gRPC sends final `grpc-status` and `grpc-message` in trailing `HEADERS` frames after response messages, allowing streaming calls to fail cleanly even after sending initial messages.

Sources: [gRPC over HTTP/2 Specification](https://github.com/grpc/grpc/blob/master/doc/PROTOCOL-HTTP2.md), [RFC 9113 (HTTP/2)](https://www.rfc-editor.org/rfc/rfc9113)

## 3. What are Protocol Buffers, and what is the purpose of a `.proto` file?

Protocol Buffers (Protobuf) are a language- and platform-neutral binary serialization format for structured data. A `.proto` file (`app/src/main/proto/flood_monitor.proto`) serves as the single source of truth for:
- Data schemas (`message Station`, `Measurement`, `Location`, `Alert`) and enums (`WarningLevel`, `StationStatus`)
- Service interfaces and RPC signatures (`service FloodMonitorService`)
- Code generation rules (`package`, `java_package`, `java_multiple_files`)

From this file, `protoc` and gRPC plugins generate matching message types and stubs for both the JVM server and the Python client.

Sources: [Protocol Buffers Overview](https://protobuf.dev/overview/), [Proto3 Language Guide](https://protobuf.dev/programming-guides/proto3/)

## 4. Which parts of the Java code are generated, and which parts must developers implement?

- **Generated** (into `app/build/generated/sources/proto/main/` during `./gradlew build`):
  - Immutable Protobuf message classes, builders, parsers, and enums (`Station`, `Measurement`, `WarningLevel`, etc.)
  - Service descriptor, base class (`FloodMonitorServiceGrpc.FloodMonitorServiceImplBase`), method dispatch handlers, and client stubs (`BlockingStub`, `Stub` async, `FutureStub`, `BlockingV2Stub`).
- **Developer-implemented**:
  - Domain classes (`domain/`), thread-safe repositories (`repository/`), business logic & simulation (`StationService`), explicit mappers (`GrpcMapper`), service implementation extending `FloodMonitorServiceImplBase` (`FloodMonitorGrpcService`), streaming lifecycle/backpressure (`MeasurementStreamRegistry`), exception-to-status mapping (`GrpcExceptionAdvice`), and automated tests.

Sources: [gRPC Java Generated Code](https://grpc.io/docs/languages/java/generated-code/), [gRPC Java Basics](https://grpc.io/docs/languages/java/basics/)

## 5. How do unary, server-streaming, client-streaming, and bidirectional-streaming RPCs differ?

| Type | Client sends | Server sends | Use case in FloodMonitor |
|---|---|---|---|
| **Unary** | 1 request | 1 response | `ListStations`, `GetStation`, `GetLatestMeasurement`, `ListMeasurements`, `ListAlerts` |
| **Server-streaming** | 1 request | Stream of N responses | `SubscribeMeasurements` (live measurement updates) |
| **Client-streaming** | Stream of N requests | 1 response | Optional: batch-uploading sensor readings |
| **Bidirectional-streaming** | Stream of requests | Stream of responses | Optional: interactive filter updates on a live stream |

Sources: [gRPC Core Concepts](https://grpc.io/docs/what-is-grpc/core-concepts/), [gRPC Java Basics](https://grpc.io/docs/languages/java/basics/)

## 6. Why must Protocol Buffer field numbers remain stable?

In the Protobuf binary wire format, fields are encoded as `(field_number << 3) | wire_type` — field names are **not** transmitted on the wire. Changing or reusing a field number causes existing clients/servers using the older `.proto` to misinterpret values or fail decoding. Deleted fields must have their numbers marked `reserved` so they are never reassigned.

Sources: [Protobuf Encoding](https://protobuf.dev/programming-guides/encoding/), [Updating a Proto Definition](https://protobuf.dev/programming-guides/proto3/#updating)

## 7. How do an omitted scalar field and a field containing its default value differ? How can field presence be represented?

In standard `proto3` (no-presence semantics), scalar fields (`bool`, `int32`, `string`, enums) default to `false`, `0`, `""`, or `0` enum, and default values are omitted on the wire — making "unset" indistinguishable from `false` or `0`.
Explicit presence (`optional` keyword in proto3, e.g., `optional bool is_active = 2;`, `optional int32 limit = 4;`) generates `has...()` / `HasField(...)` checks so the server distinguishes:
- `is_active` omitted -> no filter (`null`) vs `is_active = false` -> only inactive stations
- `limit` omitted -> default `100` vs `limit = 0` -> rejected (`INVALID_ARGUMENT`)

Sub-messages (`google.protobuf.Timestamp`, wrapper types like `google.protobuf.BoolValue`) also always track presence.

Sources: [Protobuf Field Presence](https://protobuf.dev/programming-guides/field_presence/), [Proto3 Default Values](https://protobuf.dev/programming-guides/proto3/#default)

## 8. How do gRPC status codes differ from HTTP status codes?

HTTP status codes (`200`, `400`, `404`, `406`, `500`) represent document/transport outcomes in headers before the response body. Even when HTTP/2 is used underneath, gRPC carries `HTTP 200` on the transport headers and communicates RPC outcomes via 17 standardized `Status.Code` values (`OK`, `INVALID_ARGUMENT`, `NOT_FOUND`, `DEADLINE_EXCEEDED`, `CANCELLED`, `RESOURCE_EXHAUSTED`, `UNAVAILABLE`, `INTERNAL`, etc.) in HTTP/2 trailers (`grpc-status` and `grpc-message`). This works uniformly for both unary and mid-stream failures.

Sources: [gRPC Status Codes](https://grpc.io/docs/guides/status-codes/), [gRPC Status Codes Spec](https://github.com/grpc/grpc/blob/master/doc/statuscodes.md)

## 9. What are deadlines and cancellation, and why are they important for long-running streams?

- **Deadline**: an absolute point in time (or relative timeout converted on the wire via `grpc-timeout`) after which the call automatically terminates with `DEADLINE_EXCEEDED` if unfinished. Prevents clients from hanging forever on stalled calls.
- **Cancellation**: explicit abort by the client (e.g., `Ctrl+C` calling `call.cancel()` in Python, or `Context.cancel()` in Java), terminating the call with `CANCELLED`.

For long-running server streams (`SubscribeMeasurements`), without cancellation/deadline handling and cleanup callbacks (`setOnCancelHandler`), abandoned client subscriptions would leak memory, queues, and background delivery work indefinitely on the server.

Sources: [gRPC Deadlines](https://grpc.io/docs/guides/deadlines/), [gRPC Cancellation](https://grpc.io/docs/guides/cancellation/)

## 10. What are the responsibilities of a channel, a stub, and a server interceptor?

- **Channel** (`ManagedChannel` / `grpc.insecure_channel`): manages the underlying HTTP/2 connection pool, name resolution, load balancing, and transport lifecycle. Expensive to create; should be reused and cleanly closed on shutdown.
- **Stub** (`FloodMonitorServiceBlockingStub`, `FloodMonitorServiceStub`): client-side proxy generated from `.proto` exposing RPC methods on top of a channel (blocking, async, or future-based).
- **Server Interceptor** (`ServerInterceptor`, e.g., Spring's `GrpcExceptionHandlerInterceptor` paired with `@GrpcAdvice`): cross-cutting middleware wrapping incoming `ServerCall` and `ServerCall.Listener` for centralized error mapping, logging, auth, or deadlines without duplicating logic across RPC methods.

Sources: [gRPC Channels](https://grpc.io/docs/guides/performance/), [gRPC Core Concepts](https://grpc.io/docs/what-is-grpc/core-concepts/), [gRPC Interceptors](https://grpc.io/docs/guides/interceptors/)

## 11. Why is a native gRPC service not consumed from browser JavaScript in exactly the same way as a REST endpoint?

Browser APIs (`fetch`, `XMLHttpRequest`) do not expose raw HTTP/2 framing, arbitrary trailing headers (`grpc-status`), or full-duplex streaming control required by the native gRPC-over-HTTP/2 wire protocol. Consuming gRPC from a browser therefore requires either:
- **gRPC-Web**: a slightly different framing protocol translated by an HTTP/1.1 or HTTP/2 reverse proxy (like Envoy) into native gRPC, or
- **REST/JSON adapter**: keeping REST endpoints (as in `StationController` / `AlertController`) for the browser web UI (`index.html`).

Sources: [gRPC-Web Overview](https://grpc.io/docs/platforms/web/basics/), [gRPC-Web Protocol Spec](https://github.com/grpc/grpc/blob/master/doc/PROTOCOL-WEB.md)

## 12. What must change when a new RPC is added to this project?

1. **Contract**: add request/response messages and `rpc` signature to `app/src/main/proto/flood_monitor.proto`.
2. **Codegen**: rebuild Java stubs (`./gradlew build`) and Python stubs (`python client-python/generate_protos.py`).
3. **Domain / Service**: add/reuse domain types, repository queries, and business logic in `StationService`.
4. **Mapper**: add explicit conversions in `GrpcMapper` if new messages/fields are introduced.
5. **Server implementation**: override the new method in `FloodMonitorGrpcService` and ensure exceptions map cleanly in `GrpcExceptionAdvice`.
6. **Client & Tests**: expose the RPC in `client-python/client.py`, add end-to-end integration tests in `FloodMonitorGrpcTest`, and update documentation.

Sources: [gRPC Java Basics](https://grpc.io/docs/languages/java/basics/)

## 13. Is gRPC always faster or more suitable than REST? Explain which workload and measurement conditions matter.

No — neither is universally better; it depends on workload and constraints:
- **Where gRPC wins**: internal service-to-service traffic, high-frequency small payloads (compact binary encoding + reused HTTP/2 connections), strict cross-language schemas, and long-lived server/bidirectional streams avoiding polling overhead.
- **Where REST/JSON wins**: public/browser-facing APIs (`curl`, browsers, Swagger UI without a gRPC-Web proxy), human-readable debugging, HTTP response caching (`ETag`/`Cache-Control` on `GET`), and dynamic/loosely coupled consumers.
- **Measurement conditions that matter**: connection reuse vs. cold TCP/TLS handshake, payload size (for multi-MB blobs serialization difference shrinks relative to I/O), compression (gzip/HPACK vs. raw JSON), protobuf reflection vs. zero-copy, and whether streaming replaces polling.

Sources: [gRPC Performance Best Practices](https://grpc.io/docs/guides/performance/), [RFC 9110 Caching/HTTP](https://www.rfc-editor.org/rfc/rfc9110)
