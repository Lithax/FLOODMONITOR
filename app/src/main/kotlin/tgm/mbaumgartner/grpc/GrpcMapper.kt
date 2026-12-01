package tgm.mbaumgartner.grpc

import com.google.protobuf.Timestamp
import org.springframework.stereotype.Component
import tgm.mbaumgartner.domain.Location
import tgm.mbaumgartner.domain.Measurement
import tgm.mbaumgartner.domain.Station
import tgm.mbaumgartner.domain.StationStatus
import tgm.mbaumgartner.domain.WarningLevel
import tgm.mbaumgartner.service.Alert
import java.time.Instant
import tgm.mbaumgartner.grpc.v1.Alert as ProtoAlert
import tgm.mbaumgartner.grpc.v1.Location as ProtoLocation
import tgm.mbaumgartner.grpc.v1.Measurement as ProtoMeasurement
import tgm.mbaumgartner.grpc.v1.Station as ProtoStation
import tgm.mbaumgartner.grpc.v1.StationStatus as ProtoStationStatus
import tgm.mbaumgartner.grpc.v1.WarningLevel as ProtoWarningLevel

@Component
class GrpcMapper {
    fun toProto(instant: Instant): Timestamp = Timestamp.newBuilder()
        .setSeconds(instant.epochSecond)
        .setNanos(instant.nano)
        .build()

    fun toInstant(timestamp: Timestamp): Instant {
        require(timestamp.nanos in 0..999_999_999) {
            "Timestamp nanos out of range: ${timestamp.nanos}"
        }
        return Instant.ofEpochSecond(timestamp.seconds, timestamp.nanos.toLong())
    }

    fun toProto(level: WarningLevel): ProtoWarningLevel = when (level) {
        WarningLevel.NORMAL -> ProtoWarningLevel.WARNING_LEVEL_NORMAL
        WarningLevel.WARNING -> ProtoWarningLevel.WARNING_LEVEL_WARNING
        WarningLevel.CRITICAL -> ProtoWarningLevel.WARNING_LEVEL_CRITICAL
        WarningLevel.UNKNOWN -> ProtoWarningLevel.WARNING_LEVEL_UNKNOWN
    }

    fun toDomain(level: ProtoWarningLevel): WarningLevel = when (level) {
        ProtoWarningLevel.WARNING_LEVEL_NORMAL -> WarningLevel.NORMAL
        ProtoWarningLevel.WARNING_LEVEL_WARNING -> WarningLevel.WARNING
        ProtoWarningLevel.WARNING_LEVEL_CRITICAL -> WarningLevel.CRITICAL
        ProtoWarningLevel.WARNING_LEVEL_UNKNOWN -> WarningLevel.UNKNOWN
        ProtoWarningLevel.WARNING_LEVEL_UNSPECIFIED, ProtoWarningLevel.UNRECOGNIZED ->
            throw IllegalArgumentException("Invalid warningLevel: $level")
    }

    fun toProto(status: StationStatus): ProtoStationStatus = when (status) {
        StationStatus.ONLINE -> ProtoStationStatus.STATION_STATUS_ONLINE
        StationStatus.MAINTENANCE -> ProtoStationStatus.STATION_STATUS_MAINTENANCE
        StationStatus.OFFLINE -> ProtoStationStatus.STATION_STATUS_OFFLINE
    }

    fun toDomain(status: ProtoStationStatus): StationStatus = when (status) {
        ProtoStationStatus.STATION_STATUS_ONLINE -> StationStatus.ONLINE
        ProtoStationStatus.STATION_STATUS_MAINTENANCE -> StationStatus.MAINTENANCE
        ProtoStationStatus.STATION_STATUS_OFFLINE -> StationStatus.OFFLINE
        ProtoStationStatus.STATION_STATUS_UNSPECIFIED, ProtoStationStatus.UNRECOGNIZED ->
            throw IllegalArgumentException("Invalid station status: $status")
    }

    fun toProto(location: Location): ProtoLocation = ProtoLocation.newBuilder()
        .setLatitude(location.latitude)
        .setLongitude(location.longitude)
        .build()

    fun toDomain(location: ProtoLocation): Location =
        Location(location.latitude, location.longitude)

    fun toProto(station: Station, currentWarningLevel: WarningLevel): ProtoStation = ProtoStation.newBuilder()
        .setId(station.id.toString())
        .setName(station.name)
        .setRiver(station.river)
        .setLocation(toProto(station.location))
        .setNormalWaterLevel(station.normalWaterLevel)
        .setWarningWaterLevel(station.warningWaterLevel)
        .setCriticalWaterLevel(station.criticalWaterLevel)
        .setIsActive(station.isActive)
        .setStatus(toProto(station.status))
        .setCurrentWarningLevel(toProto(currentWarningLevel))
        .build()

    fun toProto(measurement: Measurement): ProtoMeasurement = ProtoMeasurement.newBuilder()
        .setStationId(measurement.stationId.toString())
        .setTimestamp(toProto(measurement.timestamp))
        .setWaterLevel(measurement.waterLevel)
        .setFlowRate(measurement.flowRate)
        .setRainfall(measurement.rainfall)
        .setTemperature(measurement.temperature)
        .setBatteryLevel(measurement.batteryLevel)
        .setStatus(toProto(measurement.status))
        .setWarningLevel(toProto(measurement.warningLevel))
        .build()

    fun toProto(alert: Alert, effectiveWarningLevel: WarningLevel): ProtoAlert = ProtoAlert.newBuilder()
        .setStation(toProto(alert.station, effectiveWarningLevel))
        .setMeasurement(toProto(alert.measurement))
        .build()
}
