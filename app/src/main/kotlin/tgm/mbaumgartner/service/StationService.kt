package tgm.mbaumgartner.service

import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import tgm.mbaumgartner.domain.Measurement
import tgm.mbaumgartner.domain.Station
import tgm.mbaumgartner.domain.StationStatus
import tgm.mbaumgartner.domain.WarningLevel
import tgm.mbaumgartner.repository.MeasurementRepository
import tgm.mbaumgartner.repository.StationRepository
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.random.Random

@Service
class StationService(
    private val stationRepository: StationRepository,
    private val measurementRepository: MeasurementRepository,
    private val publisher: MeasurementPublisher,
    private val clock: Clock = Clock.systemUTC(),
    @param:Value($$"${simulation.max-measurement-age-ms:30000}")
    private val maxMeasurementAgeMs: Long = 30000L
) {
    companion object {
        const val DEFAULT_LIMIT = 100
        const val MAX_LIMIT = 1000
    }

    @field:Value($$"${simulation.enabled:true}")
    var isEnabled: Boolean = true

    fun getStation(id: Int): Station =
        stationRepository.findById(id) ?: throw NoSuchElementException("Station with id $id not found")

    fun getStation(stationId: String): Station {
        require(stationId.isNotBlank()) { "stationId must not be blank" }
        val numericId = stationId.toIntOrNull()
            ?: throw NoSuchElementException("Station with id '$stationId' not found")
        return getStation(numericId)
    }

    fun saveStation(station: Station) {
        stationRepository.save(station)
    }

    fun getLatestMeasurement(stationId: Int): Measurement {
        getStation(stationId)
        return measurementRepository.findLatest(stationId)
            ?: throw NoSuchElementException("No measurements found for station $stationId")
    }

    fun getLatestMeasurement(stationId: String): Measurement =
        getLatestMeasurement(getStation(stationId).id)

    fun filterMeasurements(stationId: Int, filter: StationDataFilter): List<Measurement> {
        getStation(stationId)
        val effectiveLimit = filter.limit ?: DEFAULT_LIMIT
        require(effectiveLimit in 1..MAX_LIMIT) { "limit must be between 1 and $MAX_LIMIT" }
        require(filter.from == null || filter.to == null || !filter.from.isAfter(filter.to)) {
            "'from' must not be after 'to'"
        }
        return measurementRepository.findByStationId(stationId)
            .filter(filter::matches)
            .takeLast(effectiveLimit)
    }

    fun filterMeasurements(stationId: String, filter: StationDataFilter): List<Measurement> =
        filterMeasurements(getStation(stationId).id, filter)

    fun calculateWarningLevel(station: Station, waterLevel: Double): WarningLevel = when {
        !waterLevel.isFinite() || waterLevel < 0.0 -> WarningLevel.UNKNOWN
        waterLevel >= station.criticalWaterLevel -> WarningLevel.CRITICAL
        waterLevel >= station.warningWaterLevel -> WarningLevel.WARNING
        else -> WarningLevel.NORMAL
    }

    fun isOutdated(measurement: Measurement, now: Instant = clock.instant()): Boolean =
        Duration.between(measurement.timestamp, now).toMillis() > maxMeasurementAgeMs

    fun effectiveWarningLevel(station: Station, now: Instant = clock.instant()): WarningLevel {
        val latest = measurementRepository.findLatest(station.id) ?: return WarningLevel.UNKNOWN
        if (!latest.waterLevel.isFinite() || latest.waterLevel < 0.0 || isOutdated(latest, now)) {
            return WarningLevel.UNKNOWN
        }
        return latest.warningLevel
    }

    fun filterStations(filter: StationFilter): List<Station> =
        stationRepository.findAll().filter { station ->
            (filter.river == null || station.river.equals(filter.river, ignoreCase = true)) &&
                (filter.isActive == null || station.isActive == filter.isActive) &&
                (filter.warningLevel == null || effectiveWarningLevel(station) == filter.warningLevel)
        }

    fun getAlerts(filter: StationAlertFilter): List<Alert> =
        stationRepository.findAll().mapNotNull { station ->
            if (filter.river != null && !station.river.equals(filter.river, ignoreCase = true)) return@mapNotNull null
            val latest = measurementRepository.findLatest(station.id) ?: return@mapNotNull null
            if (isOutdated(latest)) return@mapNotNull null
            val level = effectiveWarningLevel(station)
            if (level != WarningLevel.WARNING && level != WarningLevel.CRITICAL) return@mapNotNull null
            if (filter.warningLevel != null && level != filter.warningLevel) return@mapNotNull null
            Alert(station, latest)
        }

    fun recordMeasurement(measurement: Measurement) {
        measurementRepository.add(measurement)
        publisher.publish(measurement)
    }

    fun clearMeasurements() {
        measurementRepository.clearAll()
    }

    @Scheduled(fixedRateString = $$"${simulation.interval:10000}")
    fun scheduledSimulation() {
        if (isEnabled) generateMeasurements()
    }

    fun generateMeasurements(now: Instant = clock.instant()) {
        for (station in stationRepository.findAll()) {
            if (!station.isActive || station.status == StationStatus.OFFLINE) continue

            val prev = measurementRepository.findLatest(station.id)
            val newWaterLevel: Double
            val newRainfall: Double
            val newTemperature: Double
            val newBatteryLevel: Double

            if (prev == null) {
                newWaterLevel = (station.normalWaterLevel + Random.nextDouble(-5.0, 5.0)).coerceAtLeast(0.0)
                newRainfall = 0.0
                newBatteryLevel = Random.nextDouble(93.0, 100.0)
                newTemperature = 15.0 + Random.nextDouble(-1.5, 1.5)
            } else {
                val rainImpact = prev.rainfall * 0.4
                val naturalDrain = (prev.waterLevel - station.normalWaterLevel) * 0.05
                val noise = Random.nextDouble(-1.0, 1.0)
                newWaterLevel = (prev.waterLevel + rainImpact - naturalDrain + noise).coerceAtLeast(0.0)
                newRainfall = (prev.rainfall + Random.nextDouble(-2.0, 2.5)).coerceAtLeast(0.0)
                newTemperature = (prev.temperature + Random.nextDouble(-0.2, 0.2)).coerceIn(-5.0, 35.0)
                newBatteryLevel = (prev.batteryLevel - Random.nextDouble(0.01, 0.05)).coerceIn(0.0, 100.0)
            }

            val newFlowRate = (newWaterLevel * 2.5).coerceAtLeast(0.0)
            val newStatus = when {
                newBatteryLevel <= 0.0 -> StationStatus.OFFLINE
                newBatteryLevel <= 15.0 -> StationStatus.MAINTENANCE
                else -> station.status
            }
            station.status = newStatus

            val newWarningLevel = calculateWarningLevel(station, newWaterLevel)

            recordMeasurement(
                Measurement(
                    stationId = station.id,
                    timestamp = now,
                    waterLevel = newWaterLevel,
                    flowRate = newFlowRate,
                    rainfall = newRainfall,
                    temperature = newTemperature,
                    batteryLevel = newBatteryLevel,
                    status = newStatus,
                    warningLevel = newWarningLevel
                )
            )
        }
    }
}

data class Alert(
    val station: Station,
    val measurement: Measurement
)

data class StationFilter(
    val river: String? = null,
    val isActive: Boolean? = null,
    val warningLevel: WarningLevel? = null
)

data class StationDataFilter(
    val from: Instant? = null,
    val to: Instant? = null,
    val limit: Int? = null,
    val warningLevel: WarningLevel? = null
) {
    fun matches(measurement: Measurement): Boolean {
        if (from != null && measurement.timestamp < from) return false
        if (to != null && measurement.timestamp > to) return false
        if (warningLevel != null && warningLevel != measurement.warningLevel) return false
        return true
    }
}

data class StationAlertFilter(
    val warningLevel: WarningLevel? = null,
    val river: String? = null
)
