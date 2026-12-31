package com.enterprise.ai.runtime.automation;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Lang;
import com.enterprise.ai.database.DatabaseClockLanguageDriver;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface RuntimeAutomationOccurrenceMapper extends BaseMapper<RuntimeAutomationOccurrenceEntity> {

    record WorkRow(String automationKey, String projectCode, String name, Long occurrenceId, String status,
                   LocalDateTime updatedAt, String snapshot) {}

    // The immutable executing version identifies the authorizer, even if the plan was edited later.
    @Select("""
            SELECT a.automation_key, a.project_code, a.name, o.id AS occurrence_id, o.status,
                   o.updated_at, o.principal_snapshot_json AS snapshot
            FROM runtime_automation a
            JOIN runtime_automation_occurrence o ON o.automation_id = a.id
            JOIN runtime_automation_version v ON v.id = o.automation_version_id AND v.automation_id = a.id
            WHERE a.tenant_id = #{tenant} AND a.status <> 'ARCHIVED' AND v.run_as_user_id = #{actor}
              AND (o.status IN ('REVIEW','PENDING','LEASED','RUNNING','RETRY')
                   OR o.id = (SELECT MAX(latest.id) FROM runtime_automation_occurrence latest
                              WHERE latest.automation_id = a.id)
                   OR (o.scheduled_at >= #{since} AND (o.status = 'REVIEWED'
                       OR o.principal_snapshot_json LIKE '%"deliveries"%')))
            """)
    List<WorkRow> personalWork(@Param("tenant") String tenant, @Param("actor") String actor,
                               @Param("since") LocalDateTime since);

    @Lang(DatabaseClockLanguageDriver.class)
    @Select("""
            SELECT COUNT(*) FROM runtime_automation_occurrence o
            JOIN runtime_automation a ON a.id = o.automation_id
            JOIN runtime_automation_execution_slot s ON s.automation_id = o.automation_id
              AND s.occurrence_id = o.id AND s.lease_token = o.lease_token
            WHERE o.id = #{id} AND o.status = 'RUNNING' AND o.lease_token = #{token}
              AND o.leased_until >= UTC_TIMESTAMP(6) AND s.leased_until >= UTC_TIMESTAMP(6)
              AND a.status IN ('ACTIVE','COMPLETED') AND a.current_version_id = #{active}
            """)
    int readyToDispatch(@Param("id") Long id, @Param("token") String token, @Param("active") Long active);

    // Commit the receipt before external I/O. Never overwrite another send or a worker that lost its lease.
    @Lang(DatabaseClockLanguageDriver.class)
    @Update("""
            UPDATE runtime_automation_occurrence
            SET principal_snapshot_json = #{after}, updated_at = UTC_TIMESTAMP(6)
            WHERE id = #{row.id} AND automation_id = #{row.automationId}
              AND automation_version_id = #{row.automationVersionId} AND status = #{row.status}
              AND principal_snapshot_json = #{row.principalSnapshotJson}
              AND ((status = 'RUNNING' AND lease_token = #{row.leaseToken} AND leased_until >= UTC_TIMESTAMP(6))
                OR status IN ('REVIEW','FAILED','DEAD','SUCCEEDED'))
            """)
    int updateReceipt(@Param("row") RuntimeAutomationOccurrenceEntity row, @Param("after") String after);

    // Match the database clock used for markRunning, complete and retry eligibility.
    @Lang(DatabaseClockLanguageDriver.class)
    @Select("SELECT UTC_TIMESTAMP(6)")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    LocalDateTime databaseUtcNow();

    @Select("SELECT * FROM runtime_automation_occurrence WHERE id = #{id} FOR UPDATE")
    RuntimeAutomationOccurrenceEntity lockById(@Param("id") Long id);

    @Lang(DatabaseClockLanguageDriver.class)
    @Select("""
            SELECT * FROM runtime_automation_occurrence
            WHERE id = #{id} AND status IN ('LEASED', 'RUNNING')
              AND leased_until < UTC_TIMESTAMP(6) FOR UPDATE
            """)
    RuntimeAutomationOccurrenceEntity lockExpiredById(@Param("id") Long id);

    @Lang(DatabaseClockLanguageDriver.class)
    @Update("""
            UPDATE runtime_automation_occurrence
            SET replay_safe = CASE WHEN status = 'LEASED' THEN 1 ELSE 0 END,
                status = #{nextStatus}, available_at = UTC_TIMESTAMP(6),
                lease_owner = NULL, lease_token = NULL, leased_until = NULL,
                last_error_code = 'AUTOMATION_LEASE_EXPIRED',
                last_error_message = 'Execution lease expired before a terminal result',
                completed_at = CASE WHEN #{nextStatus} IN ('DEAD', 'CANCELLED', 'REVIEW') THEN UTC_TIMESTAMP(6) ELSE NULL END,
                updated_at = UTC_TIMESTAMP(6)
            WHERE id = #{id} AND status IN ('LEASED', 'RUNNING') AND lease_token = #{leaseToken}
              AND leased_until < UTC_TIMESTAMP(6)
            """)
    int releaseExpired(@Param("id") Long id, @Param("leaseToken") String leaseToken,
                       @Param("nextStatus") String nextStatus);

    @Lang(DatabaseClockLanguageDriver.class)
    @Select("""
            SELECT id FROM runtime_automation_occurrence
            WHERE status IN ('LEASED', 'RUNNING') AND leased_until < UTC_TIMESTAMP(6)
            ORDER BY leased_until, id LIMIT 20
            """)
    List<Long> findRecoveryCandidateIds();

    @Lang(DatabaseClockLanguageDriver.class)
    @Select("""
            SELECT o.id
            FROM runtime_automation_occurrence o
            JOIN runtime_automation_version v ON v.id = o.automation_version_id
            JOIN runtime_automation a ON a.id = o.automation_id
            WHERE a.status <> 'ARCHIVED'
              AND o.attempt_count < o.max_attempts
              AND (
                ((o.status = 'PENDING' OR (o.status = 'RETRY' AND o.replay_safe = 1)) AND o.available_at <= UTC_TIMESTAMP(6))
                OR (o.status = 'LEASED' AND o.leased_until < UTC_TIMESTAMP(6))
              )
              AND (
                v.concurrency_policy <> 'QUEUE'
                OR NOT EXISTS (
                    SELECT 1 FROM runtime_automation_occurrence active
                    WHERE active.automation_id = o.automation_id
                      AND active.id <> o.id
                      AND active.status IN ('LEASED', 'RUNNING')
                      AND active.leased_until >= UTC_TIMESTAMP(6)
                )
              )
              AND (
                v.concurrency_policy <> 'ALLOW'
                OR (
                    SELECT COUNT(*) FROM runtime_automation_occurrence active
                    WHERE active.automation_id = o.automation_id
                      AND active.id <> o.id
                      AND active.status IN ('LEASED', 'RUNNING')
                      AND active.leased_until >= UTC_TIMESTAMP(6)
                ) < v.max_concurrent_runs
              )
            ORDER BY o.priority DESC, o.available_at ASC, o.id ASC
            LIMIT 1
            """)
    Long findLeaseCandidateId();

    @Lang(DatabaseClockLanguageDriver.class)
    @Update("""
            UPDATE runtime_automation_occurrence
            SET status = 'LEASED', lease_owner = #{leaseOwner}, lease_token = #{leaseToken},
                leased_until = #{leasedUntil}, attempt_count = attempt_count + 1,
                updated_at = UTC_TIMESTAMP(6)
            WHERE id = #{id}
              AND attempt_count < max_attempts
              AND (
                ((status = 'PENDING' OR (status = 'RETRY' AND replay_safe = 1)) AND available_at <= UTC_TIMESTAMP(6))
                OR (status = 'LEASED' AND leased_until < UTC_TIMESTAMP(6))
              )
            """)
    int claim(@Param("id") Long id,
              @Param("leaseOwner") String leaseOwner,
              @Param("leaseToken") String leaseToken,
              @Param("leasedUntil") LocalDateTime leasedUntil);

    @Lang(DatabaseClockLanguageDriver.class)
    @Update("""
            UPDATE runtime_automation_occurrence
            SET status = 'RUNNING', trace_id = #{traceId}, started_at = COALESCE(started_at, UTC_TIMESTAMP(6)),
                updated_at = UTC_TIMESTAMP(6)
            WHERE id = #{id} AND status = 'LEASED' AND lease_token = #{leaseToken}
              AND leased_until >= UTC_TIMESTAMP(6)
            """)
    int markRunning(@Param("id") Long id,
                    @Param("leaseToken") String leaseToken,
                    @Param("traceId") String traceId);

    @Lang(DatabaseClockLanguageDriver.class)
    @Update("""
            UPDATE runtime_automation_occurrence
            SET leased_until = #{leasedUntil}, updated_at = UTC_TIMESTAMP(6)
            WHERE id = #{id} AND status IN ('LEASED', 'RUNNING') AND lease_token = #{leaseToken}
              AND leased_until >= UTC_TIMESTAMP(6)
            """)
    int renew(@Param("id") Long id,
              @Param("leaseToken") String leaseToken,
              @Param("leasedUntil") LocalDateTime leasedUntil);

    @Lang(DatabaseClockLanguageDriver.class)
    @Update("""
            UPDATE runtime_automation_occurrence
            SET interaction_id = #{interactionId}, updated_at = UTC_TIMESTAMP(6)
            WHERE id = #{id} AND lease_token = #{leaseToken}
            """)
    int recordInteraction(@Param("id") Long id,
                          @Param("leaseToken") String leaseToken,
                          @Param("interactionId") String interactionId);

    @Lang(DatabaseClockLanguageDriver.class)
    @Update("""
            UPDATE runtime_automation_occurrence
            SET status = 'SUCCEEDED', lease_owner = NULL, lease_token = NULL, leased_until = NULL,
                last_error_code = NULL, last_error_message = NULL,
                completed_at = UTC_TIMESTAMP(6), updated_at = UTC_TIMESTAMP(6)
            WHERE id = #{id} AND status = 'RUNNING' AND lease_token = #{leaseToken}
            """)
    int complete(@Param("id") Long id, @Param("leaseToken") String leaseToken);

    @Lang(DatabaseClockLanguageDriver.class)
    @Update("""
            UPDATE runtime_automation_occurrence
            SET status = #{nextStatus}, available_at = #{availableAt},
                lease_owner = NULL, lease_token = NULL, leased_until = NULL,
                last_error_code = #{errorCode}, last_error_message = #{errorMessage},
                completed_at = CASE WHEN #{nextStatus} IN ('FAILED', 'DEAD', 'CANCELLED', 'SKIPPED', 'REVIEW')
                                    THEN UTC_TIMESTAMP(6) ELSE NULL END,
                updated_at = UTC_TIMESTAMP(6)
            WHERE id = #{id} AND status IN ('LEASED', 'RUNNING') AND lease_token = #{leaseToken}
            """)
    int release(@Param("id") Long id,
                @Param("leaseToken") String leaseToken,
                @Param("nextStatus") String nextStatus,
                @Param("availableAt") LocalDateTime availableAt,
                @Param("errorCode") String errorCode,
                @Param("errorMessage") String errorMessage);

    @Lang(DatabaseClockLanguageDriver.class)
    @Update("""
            UPDATE runtime_automation_occurrence
            SET status = 'PENDING', available_at = #{availableAt},
                lease_owner = NULL, lease_token = NULL, leased_until = NULL,
                attempt_count = GREATEST(0, attempt_count - 1), updated_at = UTC_TIMESTAMP(6)
            WHERE id = #{id} AND status = 'LEASED' AND lease_token = #{leaseToken}
            """)
    int defer(@Param("id") Long id,
              @Param("leaseToken") String leaseToken,
              @Param("availableAt") LocalDateTime availableAt);

    @Lang(DatabaseClockLanguageDriver.class)
    @Update("""
            UPDATE runtime_automation_occurrence
            SET status = 'CANCELLED', last_error_code = 'AUTOMATION_CANCELLED',
                last_error_message = #{reason}, completed_at = UTC_TIMESTAMP(6), updated_at = UTC_TIMESTAMP(6)
            WHERE id = #{id} AND status IN ('PENDING', 'RETRY')
            """)
    int cancelPending(@Param("id") Long id, @Param("reason") String reason);

    @Lang(DatabaseClockLanguageDriver.class)
    @Update("""
            UPDATE runtime_automation_occurrence
            SET status = 'CANCELLED', last_error_code = 'AUTOMATION_DEACTIVATED',
                last_error_message = 'Automation was paused or archived',
                completed_at = UTC_TIMESTAMP(6), updated_at = UTC_TIMESTAMP(6)
            WHERE automation_id = #{automationId} AND status IN ('PENDING', 'RETRY')
            """)
    int cancelPendingForAutomation(@Param("automationId") Long automationId);
}
