package com.enterprise.ai.runtime.execution;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/** GraphSpec 执行取消标记；支持节点间检查与进行中异步/流式调用的硬中断回调。 */
public final class RuntimeGraphSpecExecutionCancellation {

    private final BooleanSupplier sharedStop;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final RuntimeGraphSpecExecutionCancellation parent;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    public RuntimeGraphSpecExecutionCancellation() {
        this(null, null);
    }

    public static RuntimeGraphSpecExecutionCancellation withDispatchGuard(BooleanSupplier sharedStop) {
        return new RuntimeGraphSpecExecutionCancellation(null, sharedStop);
    }

    private RuntimeGraphSpecExecutionCancellation(RuntimeGraphSpecExecutionCancellation parent, BooleanSupplier sharedStop) {
        this.parent = parent;
        this.sharedStop = sharedStop;
    }

    // Deliberately separate from isCancelled(): streamed deltas must not generate database reads.
    public boolean stopBeforeDispatch() {
        if (isCancelled()) return true;
        if ((parent != null && parent.stopBeforeDispatch()) || (sharedStop != null && sharedStop.getAsBoolean())) {
            cancel();
        }
        return isCancelled();
    }

    public boolean isCancelled() {
        return cancelled.get() || (parent != null && parent.isCancelled());
    }

    public void cancel() {
        cancelled.set(true);
        fireListeners();
    }

    /**
     * Registers a cancellation callback (e.g. aborting an in-flight model stream subscription).
     * Close the returned handle once the operation finishes to avoid retaining references.
     */
    public AutoCloseable onCancel(Runnable listener) {
        if (listener == null) {
            return () -> {
            };
        }
        if (isCancelled()) {
            runQuietly(listener);
            return () -> {
            };
        }
        Runnable registration = listener::run;
        listeners.add(registration);
        AutoCloseable parentHandle = parent != null ? parent.onCancel(this::cancel) : null;
        if (isCancelled()) {
            boolean pending = listeners.remove(registration);
            closeQuietly(parentHandle);
            if (pending) runQuietly(registration);
            return () -> {
            };
        }
        return () -> {
            listeners.remove(registration);
            closeQuietly(parentHandle);
        };
    }

    private void fireListeners() {
        for (Runnable listener : List.copyOf(listeners)) {
            if (listeners.remove(listener)) {
                runQuietly(listener);
            }
        }
    }

    private static void runQuietly(Runnable runnable) {
        try {
            runnable.run();
        } catch (Exception ignored) {
            // Never allow one cancel listener to block other listeners or cancellation itself.
        }
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (Exception ignored) {
            // Ignore cleanup failure.
        }
    }

    public static RuntimeGraphSpecExecutionCancellation none() {
        return new RuntimeGraphSpecExecutionCancellation();
    }

    public static RuntimeGraphSpecExecutionCancellation childOf(RuntimeGraphSpecExecutionCancellation parent) {
        return new RuntimeGraphSpecExecutionCancellation(parent, null);
    }
}
