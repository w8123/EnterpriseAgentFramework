package com.enterprise.ai.agent.capability.catalog.scan;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ScanProjectMapper extends BaseMapper<ScanProjectEntity> {
    default ScanProjectEntity selectByIdForUpdate(Long projectId) {
        return selectOne(Wrappers.<ScanProjectEntity>lambdaQuery()
                .eq(ScanProjectEntity::getId, projectId)
                .last("FOR UPDATE"));
    }

    @Select("SELECT id FROM capability_scan_project WHERE id = #{projectId} FOR UPDATE")
    Long lockCapabilityChanges(@Param("projectId") Long projectId);

    @Select("SELECT openapi_document FROM capability_scan_project WHERE id = #{projectId}")
    String selectOpenapiDocument(@Param("projectId") Long projectId);
}
