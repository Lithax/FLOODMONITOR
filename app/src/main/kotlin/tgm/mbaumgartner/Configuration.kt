package tgm.mbaumgartner

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import tgm.mbaumgartner.domain.Location
import tgm.mbaumgartner.domain.Station
import tgm.mbaumgartner.repository.InMemoryMeasurementRepository
import tgm.mbaumgartner.repository.InMemoryStationRepository
import tgm.mbaumgartner.repository.MeasurementRepository
import tgm.mbaumgartner.repository.StationRepository
import tgm.mbaumgartner.service.InMemoryMeasurementPublisher
import tgm.mbaumgartner.service.MeasurementPublisher
import java.time.Clock

@Configuration
class Configuration {
    @Bean
    fun clock(): Clock = Clock.systemUTC()

    @Bean
    fun stationRepository(): StationRepository = InMemoryStationRepository().apply {
        save(Station(0, "A2-Wien", "Donau", true, Location(48.2082, 16.3738), 230.0, 300.0, 400.0))
        save(Station(1, "A2-Salzburg", "Salzach", true, Location(47.8095, 13.0550), 230.0, 300.0, 400.0))
        save(Station(2, "A2-Graz", "Mur", true, Location(47.0707, 15.4395), 230.0, 300.0, 400.0))
    }

    @Bean
    fun measurementRepository(): MeasurementRepository = InMemoryMeasurementRepository()

    @Bean
    fun measurementPublisher(): MeasurementPublisher = InMemoryMeasurementPublisher()
}
