package tgm.mbaumgartner

import com.google.protobuf.CodedOutputStream
import com.google.protobuf.Timestamp
import com.google.protobuf.WireFormat
import io.grpc.CallOptions
import io.grpc.ClientCall
import io.grpc.Context
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.grpc.stub.ClientCallStreamObserver
import io.grpc.stub.ClientResponseObserver
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.grpc.test.autoconfigure.AutoConfigureTestGrpcTransport
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.grpc.client.GrpcChannelFactory
import org.springframework.grpc.server.GlobalServerInterceptor
import tgm.mbaumgartner.domain.Measurement
import tgm.mbaumgartner.domain.StationStatus
import tgm.mbaumgartner.domain.WarningLevel
import tgm.mbaumgartner.grpc.GrpcMapper
import tgm.mbaumgartner.grpc.MeasurementStreamRegistry
import tgm.mbaumgartner.grpc.v1.FloodMonitorServiceGrpc
import tgm.mbaumgartner.grpc.v1.GetLatestMeasurementRequest
import tgm.mbaumgartner.grpc.v1.GetStationRequest
import tgm.mbaumgartner.grpc.v1.ListAlertsRequest
import tgm.mbaumgartner.grpc.v1.ListMeasurementsRequest
import tgm.mbaumgartner.grpc.v1.ListStationsRequest
import tgm.mbaumgartner.grpc.v1.Station
import tgm.mbaumgartner.grpc.v1.SubscribeMeasurementsRequest
import tgm.mbaumgartner.service.StationService
import java.io.ByteArrayOutputStream
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import tgm.mbaumgartner.grpc.v1.Measurement as ProtoMeasurement
import tgm.mbaumgartner.grpc.v1.StationStatus as ProtoStationStatus
import tgm.mbaumgartner.grpc.v1.WarningLevel as ProtoWarningLevel

@SpringBootTest(
    properties = [
        "simulation.enabled=false",
        "simulation.max-measurement-age-ms=30000",
        "grpc.streaming.subscriber-queue-capacity=3"
    ]
)
@AutoConfigureTestGrpcTransport
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FloodMonitorGrpcTest {

    @TestConfiguration
    class TestConfig {
        @Bean
        @Primary
        fun testClock(): MutableClock = MutableClock(Instant.parse("2026-05-01T10:00:00Z"))

        @Bean
        @GlobalServerInterceptor
        fun delayInterceptor(): DelayInterceptor = DelayInterceptor()
    }

    class MutableClock(var currentInstant: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneId.of("UTC")
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = currentInstant
    }

    class DelayInterceptor : ServerInterceptor {
        @Volatile
        var delayMs: Long = 0

        override fun <ReqT, RespT> interceptCall(
            call: ServerCall<ReqT, RespT>,
            headers: Metadata,
            next: ServerCallHandler<ReqT, RespT>
        ): ServerCall.Listener<ReqT> {
            val d = delayMs
            if (d > 0) {
                Thread.sleep(d)
            }
            return next.startCall(call, headers)
        }
    }

    @Autowired
    private lateinit var channelFactory: GrpcChannelFactory

    @Autowired
    private lateinit var stationService: StationService

    @Autowired
    private lateinit var mapper: GrpcMapper

    @Autowired
    private lateinit var streamRegistry: MeasurementStreamRegistry

    @Autowired
    private lateinit var testClock: MutableClock

    @Autowired
    private lateinit var delayInterceptor: DelayInterceptor

    private lateinit var channel: ManagedChannel
    private lateinit var blockingStub: FloodMonitorServiceGrpc.FloodMonitorServiceBlockingStub
    private lateinit var asyncStub: FloodMonitorServiceGrpc.FloodMonitorServiceStub

    @BeforeAll
    fun setUpChannel() {
        channel = channelFactory.createChannel("local")
        blockingStub = FloodMonitorServiceGrpc.newBlockingStub(channel)
        asyncStub = FloodMonitorServiceGrpc.newStub(channel)
    }

    @AfterAll
    fun tearDownChannel() {
        channel.shutdownNow()
        channel.awaitTermination(5, TimeUnit.SECONDS)
    }

    @BeforeEach
    fun resetState() {
        testClock.currentInstant = Instant.parse("2026-05-01T10:00:00Z")
        delayInterceptor.delayMs = 0
        stationService.clearMeasurements()
        for (id in 0..2) {
            val station = stationService.getStation(id)
            station.isActive = true
            station.status = StationStatus.ONLINE
            stationService.saveStation(station)
        }
    }

    private fun seed(
        stationId: Int = 0,
        time: String,
        waterLevel: Double,
        status: StationStatus = StationStatus.ONLINE
    ) {
        val station = stationService.getStation(stationId)
        stationService.recordMeasurement(
            Measurement(
                stationId = station.id,
                timestamp = Instant.parse(time),
                waterLevel = waterLevel,
                flowRate = waterLevel * 2.5,
                rainfall = 0.0,
                temperature = 15.0,
                batteryLevel = 95.0,
                status = status,
                warningLevel = stationService.calculateWarningLevel(station, waterLevel)
            )
        )
    }

    // 1
    @Test
    fun listAllStations() {
        val resp = blockingStub.listStations(ListStationsRequest.getDefaultInstance())
        assertEquals(3, resp.stationsCount)
        assertEquals(listOf("0", "1", "2"), resp.stationsList.map { it.id })
    }

    // 2
    @Test
    fun getExistingStation() {
        val station = blockingStub.getStation(GetStationRequest.newBuilder().setStationId("0").build())
        assertEquals("0", station.id)
        assertEquals("A2-Wien", station.name)
        assertEquals("Donau", station.river)
        assertTrue(station.isActive)
        assertEquals(ProtoWarningLevel.WARNING_LEVEL_UNKNOWN, station.currentWarningLevel)
    }

    // 3
    @Test
    fun unknownStationReturnsNotFoundAndBlankReturnsInvalidArgument() {
        val notFound = assertThrows(StatusRuntimeException::class.java) {
            blockingStub.getStation(GetStationRequest.newBuilder().setStationId("99").build())
        }
        assertEquals(Status.Code.NOT_FOUND, notFound.status.code)

        val invalid = assertThrows(StatusRuntimeException::class.java) {
            blockingStub.getStation(GetStationRequest.newBuilder().setStationId("  ").build())
        }
        assertEquals(Status.Code.INVALID_ARGUMENT, invalid.status.code)
    }

    // 4
    @Test
    fun getLatestMeasurement() {
        val missing = assertThrows(StatusRuntimeException::class.java) {
            blockingStub.getLatestMeasurement(GetLatestMeasurementRequest.newBuilder().setStationId("0").build())
        }
        assertEquals(Status.Code.NOT_FOUND, missing.status.code)

        seed(0, "2026-05-01T09:59:40Z", 120.0)
        seed(0, "2026-05-01T09:59:55Z", 320.0)

        val latest = blockingStub.getLatestMeasurement(
            GetLatestMeasurementRequest.newBuilder().setStationId("0").build()
        )
        assertEquals("0", latest.stationId)
        assertEquals(320.0, latest.waterLevel)
        assertEquals(ProtoWarningLevel.WARNING_LEVEL_WARNING, latest.warningLevel)
    }

    // 5
    @Test
    fun filterMeasurementsByTimeRangeInclusiveAndAscending() {
        seed(0, "2026-05-01T08:00:00Z", 100.0)
        seed(0, "2026-05-01T09:00:00Z", 200.0)
        seed(0, "2026-05-01T10:00:00Z", 310.0)
        seed(0, "2026-05-01T11:00:00Z", 410.0)

        val resp = blockingStub.listMeasurements(
            ListMeasurementsRequest.newBuilder()
                .setStationId("0")
                .setFrom(mapper.toProto(Instant.parse("2026-05-01T09:00:00Z")))
                .setTo(mapper.toProto(Instant.parse("2026-05-01T10:00:00Z")))
                .build()
        )
        assertEquals(listOf(200.0, 310.0), resp.measurementsList.map { it.waterLevel })
    }

    // 6
    @Test
    fun fromAfterToReturnsInvalidArgument() {
        val ex = assertThrows(StatusRuntimeException::class.java) {
            blockingStub.listMeasurements(
                ListMeasurementsRequest.newBuilder()
                    .setStationId("0")
                    .setFrom(mapper.toProto(Instant.parse("2026-05-01T12:00:00Z")))
                    .setTo(mapper.toProto(Instant.parse("2026-05-01T08:00:00Z")))
                    .build()
            )
        }
        assertEquals(Status.Code.INVALID_ARGUMENT, ex.status.code)
    }

    // 7
    @Test
    fun listStationsDistinguishesOmittedIsActiveFromFalse() {
        val salzburg = stationService.getStation(1)
        salzburg.isActive = false
        stationService.saveStation(salzburg)

        val all = blockingStub.listStations(ListStationsRequest.getDefaultInstance())
        assertEquals(3, all.stationsCount)

        val inactive = blockingStub.listStations(
            ListStationsRequest.newBuilder().setIsActive(false).build()
        )
        assertEquals(listOf("1"), inactive.stationsList.map { it.id })

        val active = blockingStub.listStations(
            ListStationsRequest.newBuilder().setIsActive(true).build()
        )
        assertEquals(listOf("0", "2"), active.stationsList.map { it.id })
    }

    // 8
    @Test
    fun warningLevelCalculationAndOutdatedUnknown() {
        val station = stationService.getStation(0)
        assertEquals(WarningLevel.NORMAL, stationService.calculateWarningLevel(station, 299.9))
        assertEquals(WarningLevel.WARNING, stationService.calculateWarningLevel(station, 300.0))
        assertEquals(WarningLevel.WARNING, stationService.calculateWarningLevel(station, 399.9))
        assertEquals(WarningLevel.CRITICAL, stationService.calculateWarningLevel(station, 400.0))

        seed(0, "2026-05-01T09:59:45Z", 350.0)
        assertEquals(WarningLevel.WARNING, stationService.effectiveWarningLevel(station))

        // advance clock past max-measurement-age-ms (30s) -> becomes UNKNOWN
        testClock.currentInstant = Instant.parse("2026-05-01T10:00:16Z")
        assertEquals(WarningLevel.UNKNOWN, stationService.effectiveWarningLevel(station))

        val stations = blockingStub.listStations(
            ListStationsRequest.newBuilder()
                .setWarningLevel(ProtoWarningLevel.WARNING_LEVEL_UNKNOWN)
                .build()
        )
        assertEquals(3, stations.stationsCount)
    }

    // 9
    @Test
    fun defaultLimitAndInvalidLimits() {
        val base = Instant.parse("2026-05-01T08:00:00Z")
        repeat(110) { idx ->
            val ts = base.plusSeconds(idx.toLong())
            val station = stationService.getStation(0)
            stationService.recordMeasurement(
                Measurement(0, ts, 100.0 + idx, 250.0, 0.0, 15.0, 95.0, StationStatus.ONLINE, WarningLevel.NORMAL)
            )
        }

        val defaultResp = blockingStub.listMeasurements(
            ListMeasurementsRequest.newBuilder().setStationId("0").build()
        )
        assertEquals(100, defaultResp.measurementsCount)
        assertEquals(110.0, defaultResp.getMeasurements(0).waterLevel)
        assertEquals(209.0, defaultResp.getMeasurements(99).waterLevel)

        for (badLimit in listOf(0, -1, 1001)) {
            val ex = assertThrows(StatusRuntimeException::class.java) {
                blockingStub.listMeasurements(
                    ListMeasurementsRequest.newBuilder().setStationId("0").setLimit(badLimit).build()
                )
            }
            assertEquals(Status.Code.INVALID_ARGUMENT, ex.status.code)
        }

        val maxResp = blockingStub.listMeasurements(
            ListMeasurementsRequest.newBuilder().setStationId("0").setLimit(1000).build()
        )
        assertEquals(110, maxResp.measurementsCount)
    }

    // 10
    @Test
    fun emptyListWhenNoMeasurementsMatch() {
        seed(0, "2026-05-01T09:59:50Z", 150.0)
        val resp = blockingStub.listMeasurements(
            ListMeasurementsRequest.newBuilder()
                .setStationId("0")
                .setWarningLevel(ProtoWarningLevel.WARNING_LEVEL_CRITICAL)
                .build()
        )
        assertTrue(resp.measurementsList.isEmpty())
    }

    // 11 & 12
    @Test
    fun subscriptionDeliversOnlyNewMatchingMeasurements() {
        // Seed historical measurement that must NOT be replayed
        seed(0, "2026-05-01T09:59:50Z", 350.0)

        val received = CopyOnWriteArrayList<ProtoMeasurement>()
        val latch = CountDownLatch(2)
        val ctx = Context.current().withCancellation()
        try {
            ctx.run {
                asyncStub.subscribeMeasurements(
                    SubscribeMeasurementsRequest.newBuilder()
                        .setStationId("0")
                        .setWarningLevel(ProtoWarningLevel.WARNING_LEVEL_WARNING)
                        .build(),
                    object : io.grpc.stub.StreamObserver<ProtoMeasurement> {
                        override fun onNext(value: ProtoMeasurement) {
                            received.add(value)
                            latch.countDown()
                        }

                        override fun onError(t: Throwable) {}
                        override fun onCompleted() {}
                    }
                )
            }

            // Wait briefly for server registration before generating
            awaitCondition { streamRegistry.activeSubscriberCount(0) == 1 }

            // Non-matching station and non-matching warning level must be excluded
            seed(1, "2026-05-01T10:00:01Z", 350.0)
            seed(0, "2026-05-01T10:00:02Z", 150.0) // NORMAL -> excluded
            seed(0, "2026-05-01T10:00:03Z", 310.0) // WARNING -> delivered
            seed(0, "2026-05-01T10:00:04Z", 450.0) // CRITICAL -> excluded
            seed(0, "2026-05-01T10:00:05Z", 340.0) // WARNING -> delivered

            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertEquals(listOf(310.0, 340.0), received.map { it.waterLevel })
        } finally {
            ctx.cancel(null)
            ctx.close()
        }
    }

    // 13
    @Test
    fun subscriptionIsRemovedAfterClientCancellation() {
        val ctx = Context.current().withCancellation()
        ctx.run {
            asyncStub.subscribeMeasurements(
                SubscribeMeasurementsRequest.newBuilder().setStationId("0").build(),
                object : io.grpc.stub.StreamObserver<ProtoMeasurement> {
                    override fun onNext(value: ProtoMeasurement) {}
                    override fun onError(t: Throwable) {}
                    override fun onCompleted() {}
                }
            )
        }

        awaitCondition { streamRegistry.activeSubscriberCount(0) == 1 }
        ctx.cancel(null)
        ctx.close()
        awaitCondition { streamRegistry.activeSubscriberCount(0) == 0 }
        assertEquals(0, streamRegistry.activeSubscriberCount(0))
    }

    // 14
    @Test
    fun deadlineExceededForDelayedRequest() {
        delayInterceptor.delayMs = 200
        val ex = assertThrows(StatusRuntimeException::class.java) {
            blockingStub.withDeadlineAfter(30, TimeUnit.MILLISECONDS)
                .getStation(GetStationRequest.newBuilder().setStationId("0").build())
        }
        assertEquals(Status.Code.DEADLINE_EXCEEDED, ex.status.code)
    }

    // 15
    @Test
    fun mapperPreservesNanosecondTimestampsAndEnums() {
        val precise = Instant.parse("2026-05-01T10:15:30.123456789Z")
        val domain = Measurement(0, precise, 312.5, 781.25, 4.2, 16.5, 88.0, StationStatus.MAINTENANCE, WarningLevel.WARNING)
        val proto = mapper.toProto(domain)
        assertEquals(precise, mapper.toInstant(proto.timestamp))
        assertEquals(ProtoStationStatus.STATION_STATUS_MAINTENANCE, proto.status)
        assertEquals(ProtoWarningLevel.WARNING_LEVEL_WARNING, proto.warningLevel)

        for (level in WarningLevel.entries) {
            assertEquals(level, mapper.toDomain(mapper.toProto(level)))
        }
        for (status in StationStatus.entries) {
            assertEquals(status, mapper.toDomain(mapper.toProto(status)))
        }

        stationService.recordMeasurement(domain)
        val roundTrip = blockingStub.getLatestMeasurement(
            GetLatestMeasurementRequest.newBuilder().setStationId("0").build()
        )
        assertEquals(123456789, roundTrip.timestamp.nanos)
        assertEquals(ProtoStationStatus.STATION_STATUS_MAINTENANCE, roundTrip.status)
    }

    // Extra: alerts, invalid filters, slow-client RESOURCE_EXHAUSTED, backward-compatibility
    @Test
    fun listAlertsFiltersActiveAlertsAndIgnoresOutdated() {
        seed(0, "2026-05-01T09:59:55Z", 320.0) // Donau WARNING (fresh)
        seed(1, "2026-05-01T09:59:55Z", 420.0) // Salzach CRITICAL (fresh)
        seed(2, "2026-05-01T09:58:00Z", 420.0) // Mur CRITICAL but outdated (>30s)

        val allAlerts = blockingStub.listAlerts(ListAlertsRequest.getDefaultInstance())
        assertEquals(listOf("0", "1"), allAlerts.alertsList.map { it.station.id })

        val salzachOnly = blockingStub.listAlerts(
            ListAlertsRequest.newBuilder().setRiver("Salzach").build()
        )
        assertEquals(listOf("1"), salzachOnly.alertsList.map { it.station.id })

        val criticalOnly = blockingStub.listAlerts(
            ListAlertsRequest.newBuilder().setWarningLevel(ProtoWarningLevel.WARNING_LEVEL_CRITICAL).build()
        )
        assertEquals(listOf("1"), criticalOnly.alertsList.map { it.station.id })
    }

    @Test
    fun unspecifiedOrUnrecognizedWarningLevelFilterIsRejected() {
        val unspecified = assertThrows(StatusRuntimeException::class.java) {
            blockingStub.listStations(
                ListStationsRequest.newBuilder()
                    .setWarningLevel(ProtoWarningLevel.WARNING_LEVEL_UNSPECIFIED)
                    .build()
            )
        }
        assertEquals(Status.Code.INVALID_ARGUMENT, unspecified.status.code)

        val unrecognized = assertThrows(StatusRuntimeException::class.java) {
            blockingStub.listMeasurements(
                ListMeasurementsRequest.newBuilder()
                    .setStationId("0")
                    .setWarningLevelValue(99)
                    .build()
            )
        }
        assertEquals(Status.Code.INVALID_ARGUMENT, unrecognized.status.code)
    }

    @Test
    fun slowClientTerminatesWithResourceExhausted() {
        val errorRef = AtomicReference<Throwable?>()
        val firstReceived = CountDownLatch(1)
        val terminated = CountDownLatch(1)
        val controlRef = AtomicReference<ClientCallStreamObserver<SubscribeMeasurementsRequest>>()

        asyncStub.subscribeMeasurements(
            SubscribeMeasurementsRequest.newBuilder().setStationId("0").build(),
            object : ClientResponseObserver<SubscribeMeasurementsRequest, ProtoMeasurement> {
                override fun beforeStart(requestStream: ClientCallStreamObserver<SubscribeMeasurementsRequest>) {
                    requestStream.disableAutoRequestWithInitial(1)
                    controlRef.set(requestStream)
                }

                override fun onNext(value: ProtoMeasurement) {
                    firstReceived.countDown()
                    // Deliberately do NOT request more messages so client stops consuming
                }

                override fun onError(t: Throwable) {
                    errorRef.set(t)
                    terminated.countDown()
                }

                override fun onCompleted() {
                    terminated.countDown()
                }
            }
        )

        awaitCondition { streamRegistry.activeSubscriberCount(0) == 1 }
        seed(0, "2026-05-01T10:00:01Z", 150.0)
        assertTrue(firstReceived.await(3, TimeUnit.SECONDS))

        // Pump more measurements than subscriber-queue-capacity (3) while transport is backpressured
        repeat(15) { idx ->
            seed(0, "2026-05-01T10:00:%02dZ".format(2 + idx), 150.0 + idx)
            Thread.sleep(10)
        }

        assertTrue(terminated.await(5, TimeUnit.SECONDS))
        val err = errorRef.get()
        assertTrue(err is StatusRuntimeException)
        assertEquals(Status.Code.RESOURCE_EXHAUSTED, (err as StatusRuntimeException).status.code)
        awaitCondition { streamRegistry.activeSubscriberCount(0) == 0 }
    }

    @Test
    fun simulatorGeneratesMeasurementsAndStopsWhenOfflineOrInactive() {
        val wien = stationService.getStation(0)
        val graz = stationService.getStation(2)
        graz.isActive = false
        stationService.saveStation(graz)

        stationService.generateMeasurements(Instant.parse("2026-05-01T10:00:00Z"))
        val m1 = stationService.getLatestMeasurement(0)
        assertTrue(m1.waterLevel >= 0.0)
        assertTrue(m1.batteryLevel in 80.0..100.0)
        assertEquals(m1.waterLevel * 2.5, m1.flowRate, 1e-6)
        assertEquals(StationStatus.ONLINE, m1.status)
        assertTrue(stationService.filterMeasurements(2, tgm.mbaumgartner.service.StationDataFilter()).isEmpty())

        wien.status = StationStatus.OFFLINE
        stationService.saveStation(wien)
        stationService.generateMeasurements(Instant.parse("2026-05-01T10:00:10Z"))
        assertEquals(1, stationService.filterMeasurements(0, tgm.mbaumgartner.service.StationDataFilter()).size)
    }

    @Test
    fun protobufPreservesBackwardCompatibilityWithUnknownAdditiveField() {
        val original = blockingStub.getStation(GetStationRequest.newBuilder().setStationId("0").build())
        val out = ByteArrayOutputStream()
        val coded = CodedOutputStream.newInstance(out)
        original.writeTo(coded)
        // Simulate a future additive field #99 (string) appended on the wire
        coded.writeString(99, "Danube Basin Sensor")
        coded.flush()

        val parsedByOlderSchema = Station.parseFrom(out.toByteArray())
        assertEquals(original.id, parsedByOlderSchema.id)
        assertEquals(original.name, parsedByOlderSchema.name)
        assertFalse(parsedByOlderSchema.unknownFields.asMap().isEmpty())
    }

    private fun awaitCondition(timeoutMs: Long = 3000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        assertTrue(condition(), "Condition was not met within ${timeoutMs}ms")
    }
}
