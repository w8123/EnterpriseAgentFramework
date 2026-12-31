package com.enterprise.ai.agent.capability.catalog.scan;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ScanProjectMapper extends BaseMapper<ScanProjectEntity> {
    @Select("SELECT project_id FROM capability_retired_project WHERE project_code=#{code} FOR UPDATE")
    java.util.Optional<Long> retiredId(@Param("code") String code);

    @org.apache.ibatis.annotations.Insert("""
            INSERT INTO capability_retired_project(project_id, project_code, retired_by)
            VALUES (#{id}, #{code}, #{actor})
            """)
    int retire(@Param("id") Long id, @Param("code") String code, @Param("actor") Long actor);

    @org.apache.ibatis.annotations.Update("""
            UPDATE capability_scan_project SET sdk_partitioned = #{partitioned}
            WHERE id = #{projectId} AND sdk_partitioned IS NULL
            """)
    int setInitialSdkMode(@Param("projectId") Long projectId, @Param("partitioned") boolean partitioned);

    default ScanProjectEntity selectByIdForUpdate(Long projectId) {
        return selectOne(Wrappers.<ScanProjectEntity>lambdaQuery()
                .eq(ScanProjectEntity::getId, projectId)
                .last("FOR UPDATE"));
    }

    @Select("SELECT id FROM capability_scan_project WHERE id = #{projectId} FOR UPDATE")
    Long lockCapabilityChanges(@Param("projectId") Long projectId);

    @Delete("DELETE FROM capability_module_reference WHERE project_id = #{projectId}")
    int deleteModuleReferences(@Param("projectId") Long projectId);

    @Delete("DELETE FROM capability_module_assignment WHERE project_id = #{projectId}")
    int deleteModuleAssignments(@Param("projectId") Long projectId);

    @Delete("DELETE FROM capability_project_module WHERE project_id = #{projectId}")
    int deleteProjectModules(@Param("projectId") Long projectId);

    @Select("SELECT openapi_document FROM capability_scan_project WHERE id = #{projectId}")
    String selectOpenapiDocument(@Param("projectId") Long projectId);
}
