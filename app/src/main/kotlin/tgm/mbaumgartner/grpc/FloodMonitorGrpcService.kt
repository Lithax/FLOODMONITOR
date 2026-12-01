package tgm.mbaumgartner.grpc

import io.grpc.stub.ServerCallStreamObserver
import io.grpc.stub.StreamObserver
import org.springframework.grpc.server.service.GrpcService
import tgm.mbaumgartner.domain.WarningLevel
import tgm.mbaumgartner.grpc.v1.FloodMonitorServiceGrpc
import tgm.mbaumgartner.grpc.v1.GetLatestMeasurementRequest
import tgm.mbaumgartner.grpc.v1.GetStationRequest
import tgm.mbaumgartner.grpc.v1.ListAlertsRequest
import tgm.mbaumgartner.grpc.v1.ListAlertsResponse
import tgm.mbaumgartner.grpc.v1.ListMeasurementsRequest
import tgm.mbaumgartner.grpc.v1.ListMeasurementsResponse
import tgm.mbaumgartner.grpc.v1.ListStationsRequest
import tgm.mbaumgartner.grpc.v1.ListStationsResponse
import tgm.mbaumgartner.grpc.v1.Measurement
import tgm.mbaumgartner.grpc.v1.Station
import tgm.mbaumgartner.grpc.v1.SubscribeMeasurementsRequest
import tgm.mbaumgartner.service.StationAlertFilter
import tgm.mbaumgartner.service.StationDataFilter
import tgm.mbaumgartner.service.StationFilter
import tgm.mbaumgartner.service.StationService
import tgm.mbaumgartner.grpc.v1.WarningLevel as ProtoWarningLevel

@GrpcService
class FloodMonitorGrpcService(
    private val stationService: StationService,
    private val mapper: GrpcMapper,
    private val streamRegistry: MeasurementStreamRegistry
) : FloodMonitorServiceGrpc.FloodMonitorServiceImplBase() {

    override fun listStations(
        request: ListStationsRequest,
        responseObserver: StreamObserver<ListStationsResponse>
    ) {
        val filter = StationFilter(
            river = optionalNonBlank(request.hasRiver(), request.river, "river"),
            isActive = if (request.hasIsActive()) request.isActive else null,
            warningLevel = optionalWarningLevel(request.hasWarningLevel(), request.warningLevel)
        )
        val stations = stationService.filterStations(filter)
            .map { mapper.toProto(it, stationService.effectiveWarningLevel(it)) }
        reply(responseObserver, ListStationsResponse.newBuilder().addAllStations(stations).build())
    }

    override fun getStation(
        request: GetStationRequest,
        responseObserver: StreamObserver<Station>
    ) {
        val station = stationService.getStation(request.stationId)
        reply(responseObserver, mapper.toProto(station, stationService.effectiveWarningLevel(station)))
    }

    override fun getLatestMeasurement(
        request: GetLatestMeasurementRequest,
        responseObserver: StreamObserver<Measurement>
    ) {
        val measurement = stationService.getLatestMeasurement(request.stationId)
        reply(responseObserver, mapper.toProto(measurement))
    }

    override fun listMeasurements(
        request: ListMeasurementsRequest,
        responseObserver: StreamObserver<ListMeasurementsResponse>
    ) {
        val filter = StationDataFilter(
            from = if (request.hasFrom()) mapper.toInstant(request.from) else null,
            to = if (request.hasTo()) mapper.toInstant(request.to) else null,
            limit = if (request.hasLimit()) request.limit else null,
            warningLevel = optionalWarningLevel(request.hasWarningLevel(), request.warningLevel)
        )
        val measurements = stationService.filterMeasurements(request.stationId, filter)
            .map(mapper::toProto)
        reply(responseObserver, ListMeasurementsResponse.newBuilder().addAllMeasurements(measurements).build())
    }

    override fun listAlerts(
        request: ListAlertsRequest,
        responseObserver: StreamObserver<ListAlertsResponse>
    ) {
        val filter = StationAlertFilter(
            river = optionalNonBlank(request.hasRiver(), request.river, "river"),
            warningLevel = optionalWarningLevel(request.hasWarningLevel(), request.warningLevel)
        )
        val alerts = stationService.getAlerts(filter)
            .map { mapper.toProto(it, it.measurement.warningLevel) }
        reply(responseObserver, ListAlertsResponse.newBuilder().addAllAlerts(alerts).build())
    }

    override fun subscribeMeasurements(
        request: SubscribeMeasurementsRequest,
        responseObserver: StreamObserver<Measurement>
    ) {
        val warningFilter = optionalWarningLevel(request.hasWarningLevel(), request.warningLevel)
        val station = stationService.getStation(request.stationId)
        val serverObserver = responseObserver as ServerCallStreamObserver<Measurement>
        streamRegistry.register(station.id, warningFilter, serverObserver)
    }

    private fun optionalNonBlank(present: Boolean, value: String, field: String): String? {
        if (!present) return null
        require(value.isNotBlank()) { "$field filter must not be blank" }
        return value
    }

    private fun optionalWarningLevel(present: Boolean, value: ProtoWarningLevel): WarningLevel? =
        if (present) mapper.toDomain(value) else null

    private fun <T> reply(observer: StreamObserver<T>, response: T) {
        observer.onNext(response)
        observer.onCompleted()
    }
}
