package com.enterprise.ai.control.resources;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ControlProjectResourceGrantMapper extends BaseMapper<ControlProjectResourceGrantEntity> {

    default ControlProjectResourceGrantEntity selectByProjectCode(String projectCode) {
        if (projectCode == null || projectCode.isBlank()) {
            return null;
        }
        return selectOne(Wrappers.<ControlProjectResourceGrantEntity>lambdaQuery()
                .eq(ControlProjectResourceGrantEntity::getProjectCode, projectCode.trim()));
    }
}
