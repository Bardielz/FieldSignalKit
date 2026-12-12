package io.github.bardielz.fieldsignalkit.media

import java.util.concurrent.ArrayBlockingQueue

/** One producer, one consumer. A full queue drops input without losing its clock position. */
class Pcm16Queue(private val channels: Int, capacity: Int = 64) {
    init { require(channels > 0 && capacity > 0) }
    private class Block(var bytes: ByteArray, var count: Int = 0, var frame: Long = 0)
    private val pending = ArrayBlockingQueue<Block>(capacity + 1)
    private val free = ArrayBlockingQueue<Block>(capacity)
    private val end = Block(ByteArray(0))
    private var ended = false
    @Volatile var frames = 0L
        private set
    private var scratch = FloatArray(0)

    /** Input is borrowed only until return. Pass discard when the downstream consumer has failed. */
    @Synchronized fun offer(bytes: ByteArray, count: Int, discard: Boolean = false): Boolean {
        if (ended || count == 0) return false
        require(count in 1..bytes.size && count % 2 == 0 && count / 2 % channels == 0)
        val start = frames
        frames += count / 2 / channels
        if (discard || pending.remainingCapacity() == 1) return false
        val block = free.poll() ?: Block(ByteArray(count))
        if (block.bytes.size < count) block.bytes = ByteArray(count)
        bytes.copyInto(block.bytes, endIndex = count)
        block.count = count
        block.frame = start
        return pending.offer(block)
    }

    @Synchronized fun finishInput() {
        if (!ended) {
            ended = true
            pending.add(end)
        }
    }

    /** Called by the consumer until false. The callback borrows interleaved floats until return. */
    fun read(consume: (Long, FloatArray) -> Unit): Boolean {
        val block = pending.take()
        if (block === end) return false
        if (scratch.size != block.count / 2) scratch = FloatArray(block.count / 2)
        Pcm.decode16le(block.bytes, block.count, scratch)
        val frame = block.frame
        free.offer(block)
        consume(frame, scratch)
        return true
    }
}
