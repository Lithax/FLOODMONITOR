package tgm.mbaumgartner.service

import tgm.mbaumgartner.domain.Measurement
import java.util.concurrent.CopyOnWriteArraySet

fun interface MeasurementSubscriber {
    fun onMeasurement(measurement: Measurement)
}

interface MeasurementPublisher {
    fun subscribe(subscriber: MeasurementSubscriber): AutoCloseable
    fun publish(measurement: Measurement)
    fun subscriberCount(): Int
}

class InMemoryMeasurementPublisher : MeasurementPublisher {
    private val subscribers = CopyOnWriteArraySet<MeasurementSubscriber>()

    override fun subscribe(subscriber: MeasurementSubscriber): AutoCloseable {
        subscribers.add(subscriber)
        return AutoCloseable { subscribers.remove(subscriber) }
    }

    override fun publish(measurement: Measurement) {
        subscribers.forEach { it.onMeasurement(measurement) }
    }

    override fun subscriberCount(): Int = subscribers.size
}
