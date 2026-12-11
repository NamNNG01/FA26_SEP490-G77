package com.examprep.util;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Leader-follower micro-batcher for database operations.
 *
 * <p>A single uncontended caller executes immediately with zero artificial delay. Under burst
 * concurrency, queued operations with distinct keys are coalesced into one batch up to
 * {@code maxBatchSize} across at most {@code maxConcurrentBatches} parallel DB lanes.</p>
 */
public class MicroBatchExecutor<T extends MicroBatchExecutor.Item<R>, R> {

    public interface Item<R> {
        CompletableFuture<R> future();
    }

    private final int maxBatchSize;
    private final Function<T, Long> primaryKey;
    private final Function<T, Long> secondaryKey;
    private final Consumer<List<T>> batchRunner;
    private final ConcurrentLinkedQueue<T> queue = new ConcurrentLinkedQueue<>();
    private final Semaphore slots;

    public MicroBatchExecutor(
            int maxBatchSize,
            int maxConcurrentBatches,
            Function<T, Long> primaryKey,
            Function<T, Long> secondaryKey,
            Consumer<List<T>> batchRunner) {
        this.maxBatchSize = Math.max(1, maxBatchSize);
        this.slots = new Semaphore(Math.max(1, maxConcurrentBatches));
        this.primaryKey = primaryKey;
        this.secondaryKey = secondaryKey;
        this.batchRunner = batchRunner;
    }

    public R execute(T item) {
        queue.add(item);
        driveIfAvailable();
        return await(item.future());
    }

    private void driveIfAvailable() {
        while (!queue.isEmpty() && slots.tryAcquire()) {
            try {
                drainLoop();
            } finally {
                slots.release();
            }
        }
    }

    private void drainLoop() {
        while (true) {
            List<T> batch = new ArrayList<>(maxBatchSize);
            Set<Long> seenPrimary = new HashSet<>();
            Set<Long> seenSecondary = secondaryKey == null ? null : new HashSet<>();
            List<T> deferred = null;

            while (batch.size() < maxBatchSize) {
                T next = queue.poll();
                if (next == null) {
                    break;
                }
                Long pk = primaryKey.apply(next);
                Long sk = secondaryKey == null ? null : secondaryKey.apply(next);
                boolean uniquePk = pk == null || seenPrimary.add(pk);
                boolean uniqueSk = sk == null || seenSecondary.add(sk);
                if (uniquePk && uniqueSk) {
                    batch.add(next);
                } else {
                    if (deferred == null) {
                        deferred = new ArrayList<>();
                    }
                    deferred.add(next);
                    if (deferred.size() >= maxBatchSize * 2) {
                        break;
                    }
                }
            }

            if (batch.isEmpty()) {
                if (deferred != null) {
                    queue.addAll(deferred);
                }
                if (queue.isEmpty()) {
                    return;
                }
                continue;
            }

            try {
                batchRunner.accept(batch);
                for (T item : batch) {
                    if (!item.future().isDone()) {
                        item.future().completeExceptionally(
                                new IllegalStateException("Batch execution did not complete item"));
                    }
                }
            } catch (Throwable ex) {
                for (T item : batch) {
                    item.future().completeExceptionally(ex);
                }
            } finally {
                if (deferred != null) {
                    queue.addAll(deferred);
                }
            }
        }
    }

    private static <R> R await(CompletableFuture<R> future) {
        try {
            return future.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for micro-batch result", ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            throw new IllegalStateException(cause);
        }
    }
}
