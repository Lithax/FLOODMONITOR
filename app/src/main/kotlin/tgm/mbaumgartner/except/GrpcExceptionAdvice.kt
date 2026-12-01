package tgm.mbaumgartner.except

import io.grpc.Status
import io.grpc.StatusException
import io.grpc.StatusRuntimeException
import org.slf4j.LoggerFactory
import org.springframework.grpc.server.advice.GrpcAdvice
import org.springframework.grpc.server.advice.GrpcExceptionHandler

@GrpcAdvice
class GrpcExceptionAdvice {
    private val logger = LoggerFactory.getLogger(GrpcExceptionAdvice::class.java)

    @GrpcExceptionHandler(IllegalArgumentException::class)
    fun handleInvalidArgument(ex: IllegalArgumentException): Status =
        Status.INVALID_ARGUMENT.withDescription(ex.message ?: "Invalid request")

    @GrpcExceptionHandler(NoSuchElementException::class)
    fun handleNotFound(ex: NoSuchElementException): Status =
        Status.NOT_FOUND.withDescription(ex.message ?: "Resource not found")

    @GrpcExceptionHandler(IllegalStateException::class)
    fun handleUnavailable(ex: IllegalStateException): Status =
        Status.UNAVAILABLE.withDescription(ex.message ?: "Service temporarily unavailable")

    @GrpcExceptionHandler(SecurityException::class)
    fun handlePermissionDenied(ex: SecurityException): Status =
        Status.PERMISSION_DENIED.withDescription(ex.message ?: "Permission denied")

    @GrpcExceptionHandler(StatusRuntimeException::class)
    fun handleStatusRuntime(ex: StatusRuntimeException): Status = ex.status

    @GrpcExceptionHandler(StatusException::class)
    fun handleStatus(ex: StatusException): Status = ex.status

    @GrpcExceptionHandler(Throwable::class)
    fun handleUnexpected(ex: Throwable): Status {
        logger.error("Unexpected error while handling gRPC call", ex)
        return Status.INTERNAL.withDescription("An unexpected internal error occurred")
    }
}
