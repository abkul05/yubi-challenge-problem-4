package com.vachan.auditor.engine;

import com.vachan.auditor.model.AuditVerdict;
import com.vachan.auditor.model.CallTranscript;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Bounded-queue asynchronous audit pipeline. When the queue is full the producer
 * waits for a free slot (backpressure) instead of dropping the audit, so memory
 * stays bounded and every submitted call is audited exactly once.
 */
public final class AsyncAuditPipeline implements AutoCloseable {
    private final AuditEngine engine;
    private final ThreadPoolExecutor executor;
    private final Consumer<AuditVerdict> onComplete;

    public AsyncAuditPipeline(AuditEngine engine, int workers, int queueCapacity, Consumer<AuditVerdict> onComplete) {
        this.engine = engine;
        this.onComplete = onComplete;
        this.executor = boundedBlockingExecutor(Math.max(1, workers), Math.max(1, queueCapacity), "vachan-audit-worker");
    }

    /**
     * A fixed pool over an {@link ArrayBlockingQueue} whose rejection policy blocks
     * the caller until the queue has room. Rejection only happens after shutdown.
     */
    public static ThreadPoolExecutor boundedBlockingExecutor(int workers, int queueCapacity, String threadName) {
        RejectedExecutionHandler waitForSlot = (task, pool) -> {
            if (pool.isShutdown()) {
                throw new RejectedExecutionException("pipeline is shut down");
            }
            try {
                pool.getQueue().put(task);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new RejectedExecutionException("interrupted while waiting for a queue slot", ie);
            }
        };
        return new ThreadPoolExecutor(
                workers,
                workers,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                r -> {
                    Thread t = new Thread(r, threadName);
                    t.setDaemon(true);
                    return t;
                },
                waitForSlot
        );
    }

    /** Blocks while the queue is full; never drops. */
    public CompletableFuture<AuditVerdict> submit(CallTranscript call) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                AuditVerdict v = engine.audit(call, true);
                if (onComplete != null) {
                    onComplete.accept(v);
                }
                return v;
            }, executor);
        } catch (RejectedExecutionException closed) {
            engine.metrics().recordQueueDrop();
            throw closed;
        }
    }

    public int queueDepth() {
        return executor.getQueue().size();
    }

    public int queueCapacity() {
        return executor.getQueue().size() + executor.getQueue().remainingCapacity();
    }

    @Override
    public void close() {
        executor.shutdown();
        try {
            executor.awaitTermination(30, TimeUnit.SECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}
