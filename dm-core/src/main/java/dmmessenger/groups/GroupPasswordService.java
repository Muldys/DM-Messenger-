package dmmessenger.groups;

import dmmessenger.config.PasswordPolicy;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

final class GroupPasswordService implements AutoCloseable {
    private volatile PasswordPolicy policy = PasswordPolicy.DEFAULTS;

    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(PasswordPolicy.MAX_QUEUE_CAPACITY), task -> {
                Thread thread = new Thread(task, "dm-messenger-group-passwords");
                thread.setDaemon(true);
                return thread;
            });

    void configure(PasswordPolicy policy) {
        this.policy = Objects.requireNonNull(policy);
    }

    PasswordPolicy policy() {
        return policy;
    }

    synchronized <T> CompletableFuture<Optional<T>> submit(Supplier<T> operation) {
        // A smaller limit applies to new submissions while queued tasks finish.
        if (executor.getQueue().size() >= policy.queueCapacity()) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        PasswordTask<T> task = new PasswordTask<>(operation);
        try {
            executor.execute(task);
        } catch (RejectedExecutionException fullOrClosed) {
            task.reject();
        }
        return task.result;
    }

    @Override
    public void close() {
        for (Runnable pending : executor.shutdownNow()) {
            ((PasswordTask<?>) pending).reject();
        }
    }

    private final class PasswordTask<T> implements Runnable {
        private final Supplier<T> operation;
        private final CompletableFuture<Optional<T>> result = new CompletableFuture<>();

        private PasswordTask(Supplier<T> operation) {
            this.operation = operation;
        }

        @Override
        public void run() {
            try {
                T value = operation.get();
                if (executor.isShutdown()) reject();
                else result.complete(Optional.of(value));
            } catch (Throwable error) {
                if (executor.isShutdown()) reject();
                else result.completeExceptionally(error);
            }
        }

        private void reject() {
            result.complete(Optional.empty());
        }
    }
}
