package com.explore.aigateway.core.stream;

import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The bounded hand-off between the thread reading the provider and the thread writing to the client.
 * <p>
 * It has a fixed number of slots. A producer that finds it full waits a bounded time, and if the consumer still
 * has not made room, {@link #offer} says no and the caller ends the stream as an overrun. The alternative, an
 * unbounded queue, turns a slow client into heap growth proportional to how fast the provider generates: the
 * failure this class exists to refuse. Slots, not bytes, are the bound; the byte bound is the output cap in
 * {@link StreamLifecycle}.
 */
public final class StreamBuffer {

    private final BlockingQueue<String> queue;
    private final AtomicBoolean producerDone = new AtomicBoolean();

    public StreamBuffer(int slots) {
        if (slots < 1) {
            throw new IllegalArgumentException("a buffer needs at least one slot");
        }
        this.queue = new ArrayBlockingQueue<>(slots);
    }

    /** False when no slot freed up within {@code wait}: the consumer is too slow. Never blocks longer. */
    public boolean offer(String chunk, Duration wait) throws InterruptedException {
        return queue.offer(chunk, wait.toNanos(), TimeUnit.NANOSECONDS);
    }

    /** The next chunk, or null if none arrived within {@code wait}. */
    public String poll(Duration wait) throws InterruptedException {
        return queue.poll(wait.toNanos(), TimeUnit.NANOSECONDS);
    }

    /** Called once by the producer when it will offer nothing more, whatever the reason. */
    public void producerDone() {
        producerDone.set(true);
    }

    /** True when the producer has finished and every chunk it offered has been taken. */
    public boolean drained() {
        return producerDone.get() && queue.isEmpty();
    }

    public int size() {
        return queue.size();
    }

    public int capacity() {
        return queue.size() + queue.remainingCapacity();
    }
}
