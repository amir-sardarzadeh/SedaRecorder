package com.seda.recorder.speech

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Runs [work] on a few items at a time and returns the results in the original order. */
internal suspend fun <T, R> inParallel(items: List<T>, onProgress: (Float) -> Unit, work: suspend (T) -> R): List<R> {
    val gate = Semaphore(4)
    val done = AtomicInteger()
    return coroutineScope {
        items.map { item ->
            async {
                gate.withPermit { work(item) }.also { onProgress(done.incrementAndGet().toFloat() / items.size) }
            }
        }.awaitAll()
    }
}
