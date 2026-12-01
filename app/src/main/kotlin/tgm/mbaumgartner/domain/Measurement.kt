package tgm.mbaumgartner.domain

import java.time.Instant

data class Measurement(
    val stationId: Int,
    var timestamp: Instant,
    var waterLevel: Double,
    var flowRate: Double,
    var rainfall: Double,
    var temperature: Double,
    var batteryLevel: Double,
    var status: StationStatus,
    var warningLevel: WarningLevel
)
