package com.enterprise.ai.control.aicoding.work;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** Attribution is recorded inside the command transaction. Personal reads never load raw task or checkpoint JSON. */
@Mapper
public interface AiWorkSourceMapper {
    record Batch(String ref, String projectCode, String phase, int version, int batchRound,
                 LocalDateTime changedAt, LocalDateTime heartbeat, int completedModules, int selectedModules) {}
    record Task(String ref, String projectCode, String taskKind, String status, String managedStatus,
                String interaction, String question, LocalDateTime changedAt) {}
    record Retrofit(String ref, String projectCode, String stage, int version, LocalDateTime changedAt) {}

    @Insert("""
            INSERT INTO control_ai_work_source
              (source_kind, source_ref, project_id, project_code, initiator_id, owner_user_id, linked_task_id,
               phase, phase_revision, batch_round, changed_at)
            VALUES (#{kind}, #{ref}, #{projectId}, #{code}, #{owner}, #{owner}, #{taskId},
                    #{phase}, #{revision}, #{round}, #{now})
            """)
    int create(@Param("kind") String kind, @Param("ref") String ref, @Param("projectId") long projectId,
               @Param("code") String code, @Param("owner") long owner, @Param("taskId") String taskId,
               @Param("phase") String phase, @Param("revision") int revision,
               @Param("round") int round, @Param("now") LocalDateTime now);

    @Update("""
            UPDATE control_ai_work_source SET owner_user_id=#{user}, changed_at=#{now}
            WHERE source_kind='coding' AND source_ref=#{taskId} AND project_id=#{project}
              AND owner_user_id <> #{user}
            """)
    int managedOwner(@Param("taskId") String taskId, @Param("project") long project,
                     @Param("user") long user, @Param("now") LocalDateTime now);

    @Update("""
            UPDATE control_ai_work_source
            SET completed_modules=#{completed}, selected_modules=#{selected},
                phase_revision=CASE WHEN phase <> #{phase} THEN #{revision} ELSE phase_revision END,
                changed_at=CASE WHEN phase <> #{phase} THEN #{now} ELSE changed_at END,
                phase=#{phase}
            WHERE source_kind='onboarding' AND source_ref=#{ref} AND project_id=#{project}
              AND phase_revision <= #{revision}
              AND (phase <> #{phase} OR completed_modules <> #{completed} OR selected_modules <> #{selected})
            """)
    int phase(@Param("ref") String ref, @Param("project") long project, @Param("phase") String phase,
              @Param("revision") int revision, @Param("now") LocalDateTime now,
              @Param("completed") int completed, @Param("selected") int selected);

    @Update("""
            UPDATE control_ai_work_source SET owner_user_id=#{user}, changed_at=#{now}
            WHERE source_kind='onboarding' AND source_ref=#{ref} AND project_id=#{project}
              AND owner_user_id <> #{user} AND phase <> 'OPENED'
            """)
    int takeOver(@Param("ref") String ref, @Param("project") long project, @Param("user") long user,
                 @Param("now") LocalDateTime now);

    @Select("""
            SELECT w.source_ref AS ref,w.project_code AS projectCode,w.phase,w.phase_revision AS version,
                   w.batch_round AS batchRound,w.changed_at AS changedAt,c.last_heartbeat_at AS heartbeat,
                   w.completed_modules AS completedModules,w.selected_modules AS selectedModules
            FROM control_ai_work_source w JOIN control_project_onboarding_checkpoint c
              ON c.project_id=w.project_id AND c.project_code=w.project_code
            WHERE w.source_kind='onboarding' AND w.owner_user_id=#{user}
            """)
    List<Batch> batches(@Param("user") long user);

    @Select("""
            SELECT t.task_id AS ref,t.project_code AS projectCode,t.task_kind AS taskKind,t.execution_status AS status,
                   t.managed_execution_status AS managedStatus,t.managed_pending_interaction_id AS interaction,
                   (SELECT MIN(q.question_id) FROM control_ai_coding_task_question q
                     WHERE q.task_id=t.task_id AND q.status='OPEN') AS question,
                   t.updated_at AS changedAt
            FROM control_ai_work_source w JOIN control_ai_coding_task t
              ON w.source_ref=t.task_id AND w.project_id=t.project_id AND w.project_code=t.project_code
            WHERE w.source_kind='coding' AND w.owner_user_id=#{user}
            """)
    List<Task> tasks(@Param("user") long user);

    @Select("""
            SELECT r.record_code AS ref,r.project_code AS projectCode,r.stage,r.revision AS version,r.updated_at AS changedAt
            FROM control_ai_work_source w JOIN control_project_retrofit_record r
              ON w.source_ref=r.record_code AND w.project_id=r.project_id AND w.project_code=r.project_code
            WHERE w.source_kind='retrofit' AND w.owner_user_id=#{user} AND r.archived=0
            """)
    List<Retrofit> retrofits(@Param("user") long user);
}
