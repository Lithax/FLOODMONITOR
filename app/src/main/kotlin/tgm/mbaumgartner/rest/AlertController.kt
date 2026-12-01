package tgm.mbaumgartner.rest

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springdoc.core.annotations.ParameterObject
import org.springframework.http.MediaType.APPLICATION_JSON_VALUE
import org.springframework.http.MediaType.APPLICATION_XML_VALUE
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import tgm.mbaumgartner.domain.WarningLevel
import tgm.mbaumgartner.service.StationAlertFilter
import tgm.mbaumgartner.service.StationService

@RestController
@RequestMapping("/api/v1/alerts")
@Tag(name = "Alerts", description = "Current warnings")
class AlertController(private val stationService: StationService) {
    @Operation(summary = "Get current warnings", description = "Current active WARNING/CRITICAL levels per station, optionally filtered by warningLevel and river.")
    @GetMapping(produces = [APPLICATION_JSON_VALUE, APPLICATION_XML_VALUE])
    fun getStationAlerts(@ParameterObject filter: StationAlertFilter): ResponseEntity<List<WarningLevel>> =
        ResponseEntity.ok(stationService.getAlerts(filter).map { it.measurement.warningLevel })
}
