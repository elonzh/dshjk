package com.elonzh.dshjk.error

import kotlinx.serialization.json.JsonElement

/** Base unchecked exception for all SDK, transport, protocol, CLI, attachment, and Office errors. */
open class HarnessException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** Thrown when the `dsh` child process exits, its stdio pipe closes, or the client has already been closed. */
class TransportClosedException(message: String, cause: Throwable? = null) : HarnessException(message, cause)

/** Thrown when a local wait (handshake, RPC response, notification `next(timeout)`, or CLI/Office execution) times out. */
class RequestTimeoutException(message: String) : HarnessException(message)

/** Thrown when a JSON-RPC payload or session event violates the expected native protocol schema. */
class ProtocolException(message: String, cause: Throwable? = null) : HarnessException(message, cause)

/**
 * Thrown when the `dsh` JSON-RPC server returns a protocol error response.
 *
 * @property code JSON-RPC error code reported by `dsh`, if present.
 * @property data Optional structured error payload preserved verbatim as JSON.
 */
class RpcException(val code: Int?, message: String, val data: JsonElement? = null) : HarnessException(message)

/**
 * Thrown on an individual [com.elonzh.dshjk.client.NotificationSubscription] when durable native notifications exceed
 * [com.elonzh.dshjk.configuration.HarnessConfig.notificationBufferCapacity] before being consumed.
 */
class SlowConsumerException : HarnessException("Notification buffer exhausted; consume continuously or increase notificationBufferCapacity")

/**
 * Thrown when launching a DSH CLI profile fails or captured stdout/stderr exceeds the 1 MiB limit.
 *
 * @property profile Profile or command name that failed to execute.
 */
class CliException(val profile: String, message: String, cause: Throwable? = null) : HarnessException(message, cause)
