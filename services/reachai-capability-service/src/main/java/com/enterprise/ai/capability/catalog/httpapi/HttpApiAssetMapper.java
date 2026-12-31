package com.enterprise.ai.capability.catalog.httpapi;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface HttpApiAssetMapper extends BaseMapper<HttpApiAssetEntity> {

    @Select("SELECT * FROM capability_http_api_asset WHERE id = #{id} FOR UPDATE")
    HttpApiAssetEntity selectByIdForUpdate(@Param("id") Long id);

    record ProjectCount(Long projectId, long apiCount) { }

    @Select("""
            <script>
            SELECT project_id, COUNT(*) AS api_count
            FROM capability_http_api_asset
            WHERE project_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            GROUP BY project_id
            </script>
            """)
    List<ProjectCount> countByProject(@Param("ids") List<Long> ids);
}
