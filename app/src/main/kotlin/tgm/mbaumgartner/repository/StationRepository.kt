package tgm.mbaumgartner.repository

import tgm.mbaumgartner.domain.Station
import java.util.concurrent.ConcurrentHashMap

interface StationRepository {
    fun findAll(): List<Station>
    fun findById(id: Int): Station?
    fun save(station: Station)
}

class InMemoryStationRepository : StationRepository {
    private val stations = ConcurrentHashMap<Int, Station>()

    override fun findAll(): List<Station> = stations.values.sortedBy { it.id }

    override fun findById(id: Int): Station? = stations[id]

    override fun save(station: Station) {
        stations[station.id] = station
    }
}
