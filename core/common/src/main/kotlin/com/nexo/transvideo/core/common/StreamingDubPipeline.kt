package com.nexo.transvideo.core.common

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Producer-consumer overlapping pipeline for ASR/translation batches -> TTS synthesis.
 * Allows batch N+1 to translate while batch N is already synthesizing audio.
 */
object StreamingDubPipeline {

    suspend fun <T, R> runOverlapping(
        inputs: List<T>,
        bufferCapacity: Int = 2,
        produce: suspend (T) -> R,
        consume: suspend (index: Int, input: T, produced: R) -> Unit,
    ) = coroutineScope {
        if (inputs.isEmpty()) return@coroutineScope
        val channel = Channel<Triple<Int, T, R>>(capacity = bufferCapacity.coerceAtLeast(1))
        val producer = launch {
            try {
                for ((idx, item) in inputs.withIndex()) {
                    val produced = produce(item)
                    channel.send(Triple(idx, item, produced))
                }
            } finally {
                channel.close()
            }
        }
        val consumer = launch {
            for ((idx, item, produced) in channel) {
                consume(idx, item, produced)
            }
        }
        producer.join()
        consumer.join()
    }
}
