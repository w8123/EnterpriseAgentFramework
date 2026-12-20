package com.enterprise.ai.pipeline.document.job;

import com.enterprise.ai.domain.entity.DocumentIndexExecution;
import com.enterprise.ai.repository.DocumentIndexExecutionRepository;
import com.enterprise.ai.vector.VectorService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;

/** Reclaims unpublished writes and explicitly retired vectors with durable progress. */
@Slf4j
@Component
public class DocumentIndexReclaimer {

    static final Duration UNACKNOWLEDGED_GRACE_PERIOD = Duration.ofMinutes(15);

    private final DocumentIndexExecutionRepository executions;
    private final DocumentIndexExecutionStore store;
    private final VectorService vectors;
    private final DocumentImportJobProperties properties;
    private final Clock clock;

    @Autowired
    public DocumentIndexReclaimer(DocumentIndexExecutionRepository executions,
                                  DocumentIndexExecutionStore store,
                                  VectorService vectors,
                                  DocumentImportJobProperties properties) {
        this(executions, store, vectors, properties, Clock.systemDefaultZone());
    }

    DocumentIndexReclaimer(DocumentIndexExecutionRepository executions,
                           DocumentIndexExecutionStore store,
                           VectorService vectors,
                           DocumentImportJobProperties properties,
                           Clock clock) {
        this.executions = executions;
        this.store = store;
        this.vectors = vectors;
        this.properties = properties;
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    @Scheduled(fixedDelayString = "${reachai.knowledge.document-import-worker.cleanup-interval-ms:10000}")
    public void reclaimPending() {
        if (!properties.isEnabled()) return;
        for (var candidate : store.findReclaimable(8)) {
            try {
                var execution = store.claim(candidate, 60);
                if (execution != null) reclaim(execution);
            } catch (Exception e) {
                log.warn("索引回收暂未完成: lease={}, errorType={}", candidate.getLeaseOwner(), e.getClass().getSimpleName());
            }
        }
    }

    private void reclaim(DocumentIndexExecution execution) {
        int cursor = execution.getCleanupCursor();
        String error = null;
        try {
            var manifest = new DocumentIndexVectorManifest(execution.getVectorPrefix(), execution.getVectorCount(), execution.getSingleVectorId());
            var batch = manifest.batch(cursor, 100);
            if (store.hasPublishedReferences(execution, batch)) {
                executions.progress(execution.getLeaseOwner(), execution.getCleanupLeaseOwner(), cursor,
                        cursor, "RECLAIMING", 60, null);
                return;
            }
            for (String id : batch) {
                vectors.deleteById(execution.getCollectionName(), id);
                if (executions.checkpoint(execution.getLeaseOwner(), execution.getCleanupLeaseOwner(), cursor, cursor + 1) != 1) return;
                cursor++;
            }
        } catch (Exception e) {
            error = e.getClass().getSimpleName();
            if (error.length() > 128) error = error.substring(0, 128);
        }
        boolean swept = error == null && cursor >= execution.getVectorCount();
        boolean done = swept && (Boolean.TRUE.equals(execution.getWriteAcknowledged())
                || isUnacknowledgedGraceExpired(execution));
        int delay = error != null ? 30 : swept && !done ? 300 : 0;
        executions.progress(execution.getLeaseOwner(), execution.getCleanupLeaseOwner(), cursor,
                swept && !done ? 0 : cursor, done ? "RECLAIMED" : "RECLAIMING", delay, error);
    }

    boolean isUnacknowledgedGraceExpired(DocumentIndexExecution execution) {
        LocalDateTime anchor = execution.getCreateTime() != null
                ? execution.getCreateTime()
                : execution.getUpdateTime();
        if (anchor == null) {
            return false;
        }
        LocalDateTime cutoff = LocalDateTime.now(clock).minus(UNACKNOWLEDGED_GRACE_PERIOD);
        return !anchor.isAfter(cutoff);
    }
}
