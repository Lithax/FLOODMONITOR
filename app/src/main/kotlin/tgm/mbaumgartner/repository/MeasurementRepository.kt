package tgm.mbaumgartner.repository

import tgm.mbaumgartner.domain.Measurement
import java.util.concurrent.ConcurrentHashMap

interface MeasurementRepository {
    fun add(measurement: Measurement)
    fun findByStationId(stationId: Int): List<Measurement>
    fun findLatest(stationId: Int): Measurement?
    fun clearAll()
}

class InMemoryMeasurementRepository : MeasurementRepository {
    private val measurementsByStation = ConcurrentHashMap<Int, MutableList<Measurement>>()

    override fun add(measurement: Measurement) {
        val list = measurementsByStation.computeIfAbsent(measurement.stationId) { mutableListOf() }
        synchronized(list) {
            list.add(measurement)
        }
    }

    override fun findByStationId(stationId: Int): List<Measurement> {
        val list = measurementsByStation[stationId] ?: return emptyList()
        return synchronized(list) { list.sortedBy { it.timestamp } }
    }

    override fun findLatest(stationId: Int): Measurement? {
        val list = measurementsByStation[stationId] ?: return null
        return synchronized(list) {
            list.reduceOrNull { latest, candidate ->
                if (!candidate.timestamp.isBefore(latest.timestamp)) candidate else latest
            }
        }
    }

    override fun clearAll() {
        measurementsByStation.clear()
    }
}
