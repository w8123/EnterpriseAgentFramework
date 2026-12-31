package com.enterprise.ai.control.pageworkbench.persistence;

import com.enterprise.ai.control.mcp.application.port.PageSemanticDirectory;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Set;

@Mapper
public interface PageSemanticMapper extends PageSemanticDirectory {
    String ACTIVE = """
            SELECT page_key, name AS title, route_pattern
            FROM control_project_page
            WHERE project_id=#{projectId} AND project_code=#{code} AND lifecycle_status='ACTIVE'
            """;

    @Override
    @Select(ACTIVE + " ORDER BY id")
    List<Page> active(@Param("projectId") long projectId, @Param("code") String projectCode);

    @Override
    @Select("<script>" + ACTIVE + """
            AND (1=0
              <if test="!keys.isEmpty()">
                OR page_key IN <foreach collection="keys" item="k" open="(" separator="," close=")">#{k}</foreach>
              </if>
              <if test="!routes.isEmpty()">
                OR route_pattern IN <foreach collection="routes" item="r" open="(" separator="," close=")">#{r}</foreach>
              </if>
            )
            </script>
            """)
    List<Page> matching(@Param("projectId") long projectId, @Param("code") String projectCode,
                        @Param("keys") Set<String> keys, @Param("routes") Set<String> routes);
}
