package com.andreacovelli.whispertranscriber.queue

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What a local operation works on; job ids and history ids are separate number ranges. */
sealed interface OperationKey {
    data class Transcription(val jobId: Int) : OperationKey

    data class Summary(val historyId: Int) : OperationKey
}

/** Cancels local I/O after persisted owners have been invalidated. */
@Singleton
class OperationRegistry @Inject constructor() {
    private val lock = Any()
    private val operations = mutableMapOf<OperationKey, MutableSet<Job>>()
    private val claimMutex = Mutex()

    // Clear operations cancel waiting attempts before allowing another claim to start.
    suspend fun <T> withClaimLock(block: suspend () -> T): T = claimMutex.withLock {
        currentCoroutineContext().ensureActive()
        block()
    }

    suspend fun <T> track(key: OperationKey, block: suspend () -> T): T = coroutineScope {
        val operation = coroutineContext.job
        synchronized(lock) { operations.getOrPut(key) { mutableSetOf() }.add(operation) }
        try {
            block()
        } finally {
            synchronized(lock) {
                operations[key]?.let { jobs ->
                    jobs.remove(operation)
                    if (jobs.isEmpty()) operations.remove(key)
                }
            }
        }
    }

    fun cancel(key: OperationKey) {
        val jobs = synchronized(lock) { operations.remove(key)?.toList().orEmpty() }
        jobs.forEach { it.cancel() }
    }
}
