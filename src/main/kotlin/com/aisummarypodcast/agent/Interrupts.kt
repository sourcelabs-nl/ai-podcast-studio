package com.aisummarypodcast.agent

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlin.coroutines.cancellation.CancellationException

/**
 * True when this failure carries a real interrupt or a coroutine cancellation. Agent runs block
 * their thread, so cancellation arrives as a thread interrupt, wrapped by the library in
 * `RunException`. An `InterruptedIOException` alone does not count: a socket or HTTP client
 * timeout is one too, and a timed-out provider call is a failure, not a cancellation.
 */
internal fun Throwable.causedByInterrupt(): Boolean =
    generateSequence(this) { it.cause }.any { it is InterruptedException || it is CancellationException }

/**
 * True when this failure means the calling coroutine was cancelled. An HTTP client can turn the
 * interrupt into an `InterruptedIOException`, which looks like a timeout, so the caller's own
 * cancelled state decides first.
 */
internal suspend fun Throwable.isCancellationOfCaller(): Boolean =
    !currentCoroutineContext().isActive || causedByInterrupt()
