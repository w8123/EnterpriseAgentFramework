package com.enterprise.ai.bizindex.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enterprise.ai.bizindex.domain.entity.BusinessIndexRecord;
import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface BusinessIndexRecordRepository extends BaseMapper<BusinessIndexRecord> {
    @Select("SELECT * FROM knowledge_business_index_record WHERE index_id=#{indexId} AND biz_id=#{bizId}")
    BusinessIndexRecord find(@Param("indexId") long indexId, @Param("bizId") String bizId);

    @Select("""
        <script>
        SELECT id,biz_id,revision,payload_hash FROM knowledge_business_index_record
        WHERE index_id=#{indexId} AND biz_id IN
        <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
        </script>
        """)
    List<BusinessIndexRecord> revisions(@Param("indexId") long indexId, @Param("ids") List<String> ids);

    @Select("""
        SELECT * FROM knowledge_business_index_record
        WHERE index_id=#{indexId} AND tombstone=0 AND id>#{cursor} ORDER BY id LIMIT 64
        """)
    List<BusinessIndexRecord> page(@Param("indexId") long indexId, @Param("cursor") long cursor);

    @Select("SELECT COUNT(*) FROM knowledge_business_index_record WHERE index_id=#{indexId} AND tombstone=0")
    long countLive(long indexId);

    @Delete("DELETE FROM knowledge_business_index_record WHERE index_id=#{indexId}")
    void removeIndex(long indexId);
}
