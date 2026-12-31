package com.enterprise.ai.runtime.api;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Blocking SSE turns must leave the common pool free for HTTP client completions. */
@Component
public final class AgentStreamExecutor implements DisposableBean {
    private final ThreadPoolExecutor workers;

    public AgentStreamExecutor(@Value("${reachai.runtime.agent-stream.max-concurrent:32}") int limit) {
        var sequence = new AtomicInteger();
        workers = new ThreadPoolExecutor(0, limit, 60, TimeUnit.SECONDS, new SynchronousQueue<>(), task -> {
            var worker = new Thread(task, "reachai-agent-stream-" + sequence.incrementAndGet());
            worker.setDaemon(true);
            return worker;
        });
    }

    /** Never queue a stale turn or run a rejected turn on the servlet thread. */
    public boolean tryStart(Runnable turn) {
        try {
            workers.execute(turn);
            return true;
        } catch (RejectedExecutionException unavailable) {
            return false;
        }
    }

    @Override
    public void destroy() {
        workers.shutdownNow();
    }
}
