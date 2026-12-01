package tgm.mbaumgartner.rest

import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlElementWrapper
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlProperty
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlRootElement
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springdoc.core.annotations.ParameterObject
import org.springframework.http.MediaType.APPLICATION_JSON_VALUE
import org.springframework.http.MediaType.APPLICATION_XML_VALUE
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import tgm.mbaumgartner.domain.Measurement
import tgm.mbaumgartner.domain.Station
import tgm.mbaumgartner.service.StationDataFilter
import tgm.mbaumgartner.service.StationFilter
import tgm.mbaumgartner.service.StationService

@RestController
@RequestMapping("/api/v1/stations")
@Tag(name = "Stations", description = "Measuring stations and their measurements")
class StationController(private val stationService: StationService) {
    @Operation(summary = "Get all stations", description = "Optionally filtered by river, isActive and the current warningLevel.")
    @GetMapping(produces = [APPLICATION_JSON_VALUE, APPLICATION_XML_VALUE])
    fun getStations(@ParameterObject filter: StationFilter): ResponseEntity<StationsResponse> =
        ResponseEntity.ok(StationsResponse(stationService.filterStations(filter)))

    @Operation(summary = "Get a single station", description = "404 if the station id is unknown.")
    @GetMapping("/{stationId}", produces = [APPLICATION_JSON_VALUE, APPLICATION_XML_VALUE])
    fun getStation(@PathVariable stationId: Int): ResponseEntity<Station> =
        ResponseEntity.ok(stationService.getStation(stationId))

    @Operation(summary = "Get historical measurements", description = "Filter by from/to (ISO-8601), warningLevel and limit (1-1000, returns the most recent ones). 400 if limit is out of range or from is after to.")
    @GetMapping("/{stationId}/measurements", produces = [APPLICATION_JSON_VALUE, APPLICATION_XML_VALUE])
    fun getStationMeasurements(
        @PathVariable stationId: Int,
        @ParameterObject filter: StationDataFilter
    ): ResponseEntity<Collection<Measurement>> =
        ResponseEntity.ok(stationService.filterMeasurements(stationId, filter))

    @Operation(summary = "Get the latest measurement of a station", description = "404 if the station is unknown or has no measurement yet.")
    @GetMapping("/{stationId}/measurements/latest", produces = [APPLICATION_JSON_VALUE, APPLICATION_XML_VALUE])
    fun getStationLatestMeasurement(@PathVariable stationId: Int): ResponseEntity<Measurement> =
        ResponseEntity.ok(stationService.getLatestMeasurement(stationId))
}

@JacksonXmlRootElement(localName = "stations")
data class StationsResponse(
    @get:JacksonXmlElementWrapper(useWrapping = false)
    @get:JacksonXmlProperty(localName = "station")
    val stations: Collection<Station>
)
