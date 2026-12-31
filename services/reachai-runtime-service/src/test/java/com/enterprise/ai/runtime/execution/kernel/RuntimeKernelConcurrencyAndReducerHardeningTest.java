package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression tests for A3-01 (nested fan-out + timeout cross-pool deadlock & orphan task cancellation),
 * A3-04 (second/third-level nested path reducers & Set/array deep copy), and A3-06 (GuardedEventSink lock synchronization).
 */
class RuntimeKernelConcurrencyAndReducerHardeningTest {

    @Test
    @SuppressWarnings("unchecked")
    void nestedStateReducersAccumulateSecondAndThirdLevelNamespaceFieldsAcrossParallelBranches() {
        GraphSpec graph = new GraphSpec();
        graph.setStateSchema(Map.of(
                "reducers", Map.of(
                        "var.metrics.total", "sum",
                        "var.audit.items", "append",
                        "conversation.profile.tags", "append",
                        "deep.nested.counter", "sum"
                )));

        Map<String, Object> baseline = new LinkedHashMap<>();
        baseline.put("var", Map.of(
                "metrics", Map.of("total", 10L, "untouched", "keep"),
                "audit", Map.of("items", List.of("init")),
                "deep", Map.of("nested", Map.of("counter", 1L))
        ));
        baseline.put("conversation", Map.of(
                "profile", Map.of("tags", List.of("base"))
        ));

        Map<String, Object> target = RuntimeContextCopies.copy(baseline);
        Map<String, Object> branchA = RuntimeContextCopies.copy(baseline);
        ((Map<String, Object>) ((Map<String, Object>) branchA.get("var")).get("metrics")).put("total", 15L); // +5
        ((List<Object>) ((Map<String, Object>) ((Map<String, Object>) branchA.get("var")).get("audit")).get("items")).add("branchA");
        ((Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) branchA.get("var")).get("deep")).get("nested")).put("counter", 4L); // +3
        ((List<Object>) ((Map<String, Object>) ((Map<String, Object>) branchA.get("conversation")).get("profile")).get("tags")).add("vip");

        Map<String, Object> branchB = RuntimeContextCopies.copy(baseline);
        ((Map<String, Object>) ((Map<String, Object>) branchB.get("var")).get("metrics")).put("total", 22L); // +12
        ((List<Object>) ((Map<String, Object>) ((Map<String, Object>) branchB.get("var")).get("audit")).get("items")).add("branchB");
        ((Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) branchB.get("var")).get("deep")).get("nested")).put("counter", 6L); // +5
        ((List<Object>) ((Map<String, Object>) ((Map<String, Object>) branchB.get("conversation")).get("profile")).get("tags")).add("apac");

        RuntimeStateReducerSupport.mergeBranch(graph, target, baseline, branchA, Set.of());
        RuntimeStateReducerSupport.mergeBranch(graph, target, baseline, branchB, Set.of());

        Map<String, Object> mergedVar = (Map<String, Object>) target.get("var");
        Map<String, Object> mergedMetrics = (Map<String, Object>) mergedVar.get("metrics");
        assertEquals(27L, ((Number) mergedMetrics.get("total")).longValue());
        assertEquals("keep", mergedMetrics.get("untouched"));
        assertEquals(27L, ((Number) target.get("var.metrics.total")).longValue());

        Map<String, Object> mergedAudit = (Map<String, Object>) mergedVar.get("audit");
        assertEquals(List.of("init", "branchA", "branchB"), mergedAudit.get("items"));

        Map<String, Object> mergedDeep = (Map<String, Object>) ((Map<String, Object>) mergedVar.get("deep")).get("nested");
        assertEquals(9L, ((Number) mergedDeep.get("counter")).longValue());

        Map<String, Object> mergedConv = (Map<String, Object>) target.get("conversation");
        Map<String, Object> mergedProfile = (Map<String, Object>) mergedConv.get("profile");
        assertEquals(List.of("base", "vip", "apac"), mergedProfile.get("tags"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void contextCopiesDeepClonesSetsPrimitiveArraysAndObjectArraysWithoutSharingMutableReferences() {
        Set<Map<String, Object>> originalSet = new LinkedHashSet<>();
        Map<String, Object> elemMap = new LinkedHashMap<>();
        elemMap.put("k", "v1");
        originalSet.add(elemMap);

        byte[] rawBytes = new byte[]{1, 2, 3, 4};
        int[] rawInts = new int[]{10, 20};
        Object[] objArray = new Object[]{new LinkedHashMap<>(Map.of("nestedKey", "orig")), new LinkedHashSet<>(List.of("s1"))};
        String[] strArray = new String[]{"alpha", "beta"};

        Map<String, Object> source = new LinkedHashMap<>();
        source.put("setVal", originalSet);
        source.put("bytesVal", rawBytes);
        source.put("intsVal", rawInts);
        source.put("objArray", objArray);
        source.put("strArray", strArray);

        Map<String, Object> copied = RuntimeContextCopies.copy(source);

        Set<Map<String, Object>> copiedSet = (Set<Map<String, Object>>) copied.get("setVal");
        assertNotSame(originalSet, copiedSet);
        assertTrue(copiedSet instanceof LinkedHashSet);
        Map<String, Object> copiedElem = copiedSet.iterator().next();
        assertNotSame(elemMap, copiedElem);
        copiedElem.put("k", "mutated");
        assertEquals("v1", elemMap.get("k"));

        byte[] copiedBytes = (byte[]) copied.get("bytesVal");
        assertNotSame(rawBytes, copiedBytes);
        assertArrayEquals(rawBytes, copiedBytes);
        copiedBytes[0] = 99;
        assertEquals(1, rawBytes[0]);

        int[] copiedInts = (int[]) copied.get("intsVal");
        assertNotSame(rawInts, copiedInts);
        copiedInts[1] = 777;
        assertEquals(20, rawInts[1]);

        Object[] copiedObjArray = (Object[]) copied.get("objArray");
        assertNotSame(objArray, copiedObjArray);
        ((Map<String, Object>) copiedObjArray[0]).put("nestedKey", "changed");
        ((Set<String>) copiedObjArray[1]).add("s2");
        assertEquals("orig", ((Map<String, Object>) objArray[0]).get("nestedKey"));
        assertEquals(Set.of("s1"), objArray[1]);

        String[] copiedStrArray = (String[]) copied.get("strArray");
        assertNotSame(strArray, copiedStrArray);
        copiedStrArray[0] = "omega";
        assertEquals("alpha", strArray[0]);
    }

    @Test
    void nestedTimedFanOutAcrossAll16PoolWorkersDegradesToSequentialWithoutCrossPoolDeadlock() throws Exception {
        RuntimeConcurrentNodeRunner runner = new RuntimeConcurrentNodeRunner(List.of());
        // Occupy all 16 POOL threads simultaneously via 2 concurrent 8-way fan-outs;
        // each branch enters runWithTimeout (TIMEOUT_POOL) and then executes an inner 4-way runAll.
        // Without BRANCH_EXECUTION_DEPTH propagation across TIMEOUT_POOL, this deterministically deadlocked.
        ExecutorService callers = Executors.newFixedThreadPool(2);
        try {
            Callable<List<Integer>> workflowRun = () -> {
                List<Callable<Integer>> outerBranches = new ArrayList<>();
                for (int b = 0; b < 8; b++) {
                    final int branchIdx = b;
                    outerBranches.add(() -> runner.runWithTimeout(() -> {
                        assertTrue(RuntimeConcurrentNodeRunner.currentBranchExecutionDepth() > 0);
                        List<Callable<Integer>> innerTasks = new ArrayList<>();
                        for (int k = 0; k < 4; k++) {
                            final int item = k;
                            innerTasks.add(() -> branchIdx * 10 + item);
                        }
                        List<Integer> innerOut = runner.runAll(innerTasks, 4);
                        return innerOut.stream().mapToInt(Integer::intValue).sum();
                    }, 3_000L, () -> -1));
                }
                return runner.runAll(outerBranches, 8);
            };

            Future<List<Integer>> f1 = callers.submit(workflowRun);
            Future<List<Integer>> f2 = callers.submit(workflowRun);

            List<Integer> r1 = f1.get(5, TimeUnit.SECONDS);
            List<Integer> r2 = f2.get(5, TimeUnit.SECONDS);
            assertEquals(8, r1.size());
            assertEquals(8, r2.size());
            assertFalse(r1.contains(-1), "No branch should time out due to cross-pool deadlock");
            assertFalse(r2.contains(-1), "No branch should time out due to cross-pool deadlock");
            assertEquals(0, RuntimeConcurrentNodeRunner.currentBranchExecutionDepth());
        } finally {
            callers.shutdownNow();
        }
    }

    @Test
    void runAllCancelsInFlightAndQueuedTasksWhenFirstTaskFails() throws Exception {
        RuntimeConcurrentNodeRunner runner = new RuntimeConcurrentNodeRunner(List.of());
        CountDownLatch secondStarted = new CountDownLatch(1);
        CountDownLatch secondInterrupted = new CountDownLatch(1);
        AtomicBoolean thirdExecuted = new AtomicBoolean(false);

        List<Callable<String>> tasks = List.of(
                () -> {
                    secondStarted.await(2, TimeUnit.SECONDS);
                    throw new IllegalArgumentException("boom-task-1");
                },
                () -> {
                    secondStarted.countDown();
                    try {
                        Thread.sleep(5_000L);
                    } catch (InterruptedException ex) {
                        secondInterrupted.countDown();
                        Thread.currentThread().interrupt();
                    }
                    return "task-2";
                },
                () -> {
                    thirdExecuted.set(true);
                    return "task-3";
                }
        );

        assertThrows(IllegalArgumentException.class, () -> runner.runAll(tasks, 2));
        assertFalse(thirdExecuted.get());
        assertTrue(secondInterrupted.await(2, TimeUnit.SECONDS),
                "Sibling worker task must be cancelled/interrupted in runAll finally block");
    }

    @Test
    void interruptedCallerCancelsActiveWorkersAndSkipsQueuedTasks() throws Exception {
        var runner = new RuntimeConcurrentNodeRunner(List.of());
        var started = new CountDownLatch(2);
        var stopped = new CountDownLatch(2);
        var cancelled = new AtomicBoolean();
        var extra = new AtomicBoolean();
        Callable<String> wait = () -> {
            started.countDown();
            try {
                Thread.sleep(5000);
                return "unexpected";
            } finally {
                stopped.countDown();
            }
        };
        var caller = new Thread(() -> {
            try {
                runner.runAll(List.of(wait, wait, () -> { extra.set(true); return "extra"; }), 2);
            } catch (IllegalStateException error) {
                cancelled.set("RUNTIME_GRAPH_CANCELLED".equals(error.getMessage()) && Thread.currentThread().isInterrupted());
            }
        });
        caller.start();
        assertTrue(started.await(3, TimeUnit.SECONDS));
        caller.interrupt();
        caller.join(3000);
        assertTrue(cancelled.get());
        assertTrue(stopped.await(2, TimeUnit.SECONDS));
        assertFalse(extra.get());
    }

    @Test
    void guardedEventSinkSynchronizesCloseAndInterceptsOnNodeInputSnapshot() {
        AtomicInteger deltaCount = new AtomicInteger();
        AtomicInteger snapshotCount = new AtomicInteger();
        RuntimeGraphSpecExecutionEventSink delegate = new RuntimeGraphSpecExecutionEventSink() {
            @Override
            public void onNodeDelta(String nodeId, String nodeType, String text, Map<String, Object> safePayload) {
                deltaCount.incrementAndGet();
            }

            @Override
            public void onNodeInputSnapshot(String nodeId, Map<String, Object> state) {
                snapshotCount.incrementAndGet();
            }
        };

        Object sharedLock = new Object();
        RuntimeConcurrentNodeRunner.GuardedEventSink guarded =
                new RuntimeConcurrentNodeRunner.GuardedEventSink(delegate, Map.of("branch", 1), sharedLock);

        guarded.onNodeInputSnapshot("n1", Map.of("x", 1));
        guarded.onNodeDelta("n1", "LLM", "hello", Map.of());
        assertEquals(1, snapshotCount.get());
        assertEquals(1, deltaCount.get());

        guarded.close();
        guarded.onNodeInputSnapshot("n1", Map.of("x", 2));
        guarded.onNodeDelta("n1", "LLM", "late-delta", Map.of());
        assertEquals(1, snapshotCount.get(), "Closed GuardedEventSink must block onNodeInputSnapshot");
        assertEquals(1, deltaCount.get(), "Closed GuardedEventSink must block onNodeDelta");
    }
}
