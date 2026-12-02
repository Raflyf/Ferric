package dev.livelydesk.ferric.core

import kotlinx.coroutines.CancellationException

/**
 * Cancellation-safe replacement for `kotlin.runCatching` inside `suspend` functions/coroutines
 * so structured concurrency cancellation is never swallowed as a domain failure.
 */
inline fun <T> runCatchingCancelSafe(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }
