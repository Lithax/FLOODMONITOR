package tgm.mbaumgartner.grpc

import io.grpc.Status
import io.grpc.stub.ServerCallStreamObserver
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.event.ContextClosedEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import tgm.mbaumgartner.domain.Measurement
import tgm.mbaumgartner.domain.WarningLevel
import tgm.mbaumgartner.service.MeasurementPublisher
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import tgm.mbaumgartner.grpc.v1.Measurement as ProtoMeasurement

@Component
class MeasurementStreamRegistry(
    publisher: MeasurementPublisher,
    private val mapper: GrpcMapper,
    @param:Value($$"${grpc.streaming.subscriber-queue-capacity:64}")
    private val queueCapacity: Int = 64
) {
    private val sessions = ConcurrentHashMap.newKeySet<SubscriberSession>()
    private val executor = Executors.newVirtualThreadPerTaskExecutor()
    private val publisherSubscription = publisher.subscribe { measurement ->
        sessions.forEach { it.enqueue(measurement) }
    }

    fun register(
        stationId: Int,
        warningLevelFilter: WarningLevel?,
        observer: ServerCallStreamObserver<ProtoMeasurement>
    ) {
        val session = SubscriberSession(stationId, warningLevelFilter, observer)
        observer.setOnCancelHandler { session.cancel() }
        observer.setOnReadyHandler { session.scheduleDrain() }
        sessions.add(session)
        if (observer.isCancelled) {
            session.cancel()
        }
    }

    fun activeSubscriberCount(stationId: Int? = null): Int =
        if (stationId == null) sessions.size else sessions.count { it.stationId == stationId }

    @EventListener(ContextClosedEvent::class)
    fun shutdown() {
        publisherSubscription.close()
        sessions.toList().forEach {
            it.terminateWithError(Status.UNAVAILABLE.withDescription("Server shutting down"))
        }
        executor.shutdownNow()
    }

    private inner class SubscriberSession(
        val stationId: Int,
        private val warningLevelFilter: WarningLevel?,
        private val observer: ServerCallStreamObserver<ProtoMeasurement>
    ) {
        private val queue = ArrayBlockingQueue<Measurement>(queueCapacity)
        private val closed = AtomicBoolean(false)
        private val terminated = AtomicBoolean(false)
        private val draining = AtomicBoolean(false)
        private val observerLock = Any()

        fun enqueue(measurement: Measurement) {
            if (closed.get()) return
            if (measurement.stationId != stationId) return
            if (warningLevelFilter != null && measurement.warningLevel != warningLevelFilter) return
            if (!queue.offer(measurement)) {
                terminateWithError(
                    Status.RESOURCE_EXHAUSTED.withDescription(
                        "Subscriber queue capacity ($queueCapacity) exceeded for station $stationId"
                    )
                )
                return
            }
            scheduleDrain()
        }

        fun scheduleDrain() {
            if (closed.get() || !observer.isReady) return
            if (draining.compareAndSet(false, true)) {
                runCatching { executor.execute(::drain) }.onFailure { draining.set(false) }
            }
        }

        private fun drain() {
            try {
                while (!closed.get() && observer.isReady) {
                    val measurement = queue.poll() ?: break
                    val proto = mapper.toProto(measurement)
                    synchronized(observerLock) {
                        if (closed.get() || terminated.get() || observer.isCancelled) {
                            cancel()
                            return
                        }
                        try {
                            observer.onNext(proto)
                        } catch (ex: Throwable) {
                            terminateLocked(Status.INTERNAL.withDescription("Failed to stream measurement"))
                            return
                        }
                    }
                }
            } finally {
                draining.set(false)
                if (!closed.get() && observer.isReady && queue.isNotEmpty()) {
                    scheduleDrain()
                }
            }
        }

        fun cancel() {
            if (closed.compareAndSet(false, true)) {
                terminated.set(true)
                sessions.remove(this)
                queue.clear()
            }
        }

        fun terminateWithError(status: Status) {
            if (closed.compareAndSet(false, true)) {
                sessions.remove(this)
                queue.clear()
                synchronized(observerLock) {
                    terminateLocked(status)
                }
            }
        }

        private fun terminateLocked(status: Status) {
            if (terminated.compareAndSet(false, true) && !observer.isCancelled) {
                runCatching { observer.onError(status.asRuntimeException()) }
            }
        }
    }
}
