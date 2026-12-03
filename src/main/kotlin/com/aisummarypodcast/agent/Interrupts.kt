package com.aisummarypodcast.agent

import java.io.InterruptedIOException
import kotlin.coroutines.cancellation.CancellationException

/**
 * True when this failure is a cancelled caller rather than a broken stage. Agent runs block their
 * thread, so cancellation arrives as a thread interrupt, and the library and HTTP clients wrap it:
 * `RunException` around the node's exception, a client exception around `InterruptedIOException`.
 */
internal fun Throwable.causedByInterrupt(): Boolean =
    generateSequence(this) { it.cause }.any {
        it is InterruptedException || it is InterruptedIOException || it is CancellationException
    }
