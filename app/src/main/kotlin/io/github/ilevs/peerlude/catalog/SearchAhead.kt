package io.github.ilevs.peerlude.catalog

import java.util.logging.Logger

private const val NANOS_IN_MS = 1_000_000

private val log = Logger.getLogger("peerlude")

// Logs how long one catalog took, for the CI to show which one the search waited for.
internal fun <T> timed(
    name: String,
    block: () -> List<T>,
): Result<List<T>> {
    val started = System.nanoTime()
    val result = runCatching(block)
    val ms = (System.nanoTime() - started) / NANOS_IN_MS
    log.info { "catalog $name: ${result.map { it.size }.getOrElse { it.message }} in $ms ms" }
    return result
}
