package com.elonzh.dshjk.protocol

/**
 * Cooperative cancellation signal passed to [ApprovalHandler] and [UserQuestionHandler] callbacks.
 *
 * When the runtime cancels a pending question or the connection closes, [isCancelled] becomes `true` and the callback
 * worker thread is interrupted.
 */
class CancellationToken internal constructor() {
    @Volatile private var cancelled = false

    /** `true` once the runtime cancelled the request or the SDK connection closed. */
    val isCancelled: Boolean get() = cancelled
    internal fun cancel() { cancelled = true }
}

/**
 * Host callback handling runtime-initiated `approval/request` prompts.
 *
 * Invoked concurrently on a dedicated IO worker thread independent of the protocol reader, so implementations may
 * safely make nested SDK calls. Return [ApprovalOutcome.ALLOWED_ONCE] only after explicit user consent.
 */
fun interface ApprovalHandler {
    fun handle(request: ApprovalRequest, cancellation: CancellationToken): ApprovalResult
}

/**
 * Host callback handling runtime-initiated `user-question/ask` prompts.
 *
 * Invoked concurrently on a dedicated IO worker thread independent of the protocol reader. When returning
 * [UserQuestionResult.Answer], answer each requested question id exactly once.
 */
fun interface UserQuestionHandler {
    fun handle(request: UserQuestionRequest, cancellation: CancellationToken): UserQuestionResult
}
