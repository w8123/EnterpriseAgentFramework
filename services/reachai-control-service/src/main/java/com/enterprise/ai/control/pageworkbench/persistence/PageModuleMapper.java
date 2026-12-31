package com.enterprise.ai.control.pageworkbench.persistence;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/** Explicit projection keeps page synchronization and lifecycle writes away from manual ownership. */
@Mapper
public interface PageModuleMapper {
    record Links(String projectCode, String primaryKey, String refsJson) {}

    @Select("""
            SELECT project_code, formal_module_key AS primary_key, module_refs_json AS refs_json
            FROM control_project_page WHERE project_id=#{projectId} OR project_code=#{code}
            ORDER BY id FOR UPDATE
            """)
    List<Links> lockLinks(@Param("projectId") long projectId, @Param("code") String code);

    record Primary(String pageKey, String moduleKey) {}

    @Select("""
            SELECT page_key, formal_module_key AS module_key FROM control_project_page
            WHERE project_id = #{projectId} AND project_code = #{code}
              AND lifecycle_status = 'ACTIVE' AND formal_module_key IS NOT NULL
            """)
    List<Primary> primary(@Param("projectId") long projectId, @Param("code") String projectCode);

    record Row(Long pageId, String pageKey, String title, String status, String routePattern, String componentPath,
               String moduleKey, String moduleName, String formalModuleKey, String moduleRefsJson,
               long moduleRevision, int actionCount) {}

    @Select("""
            SELECT p.id AS page_id, p.page_key, p.name AS title, p.lifecycle_status AS status,
                   p.route_pattern, p.component_path, p.module_key, p.module_name, p.formal_module_key,
                   p.module_refs_json, p.module_revision, COALESCE(a.action_count, 0) AS action_count
            FROM control_project_page p
            LEFT JOIN (SELECT page_id, COUNT(*) AS action_count FROM control_page_action
                        WHERE project_id = #{projectId} AND project_code = #{code} AND status = 'ACTIVE'
                        GROUP BY page_id) a ON a.page_id = p.id
            WHERE p.project_id = #{projectId} AND p.project_code = #{code} AND p.lifecycle_status = 'ACTIVE'
            ORDER BY p.id
            """)
    List<Row> list(@Param("projectId") long projectId, @Param("code") String projectCode);

    @Update("""
            UPDATE control_project_page
            SET formal_module_key = #{primary,jdbcType=VARCHAR}, module_refs_json = #{refs},
                module_revision = module_revision + 1, updated_at = CURRENT_TIMESTAMP
            WHERE project_id = #{projectId} AND project_code = #{code} AND id = #{pageId}
              AND lifecycle_status = 'ACTIVE' AND module_revision = #{revision}
            """)
    int assign(@Param("projectId") long projectId, @Param("code") String projectCode,
               @Param("pageId") long pageId, @Param("primary") String primary,
               @Param("refs") String refs, @Param("revision") long revision);
}
