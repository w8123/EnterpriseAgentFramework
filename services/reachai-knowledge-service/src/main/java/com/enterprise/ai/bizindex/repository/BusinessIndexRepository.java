package com.enterprise.ai.bizindex.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enterprise.ai.bizindex.domain.entity.BusinessIndex;
import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface BusinessIndexRepository extends BaseMapper<BusinessIndex> {
    @Select("SELECT * FROM knowledge_business_index WHERE index_code = #{code}")
    BusinessIndex byCode(String code);

    @Select("SELECT * FROM knowledge_business_index WHERE id = #{id} FOR UPDATE")
    BusinessIndex lock(long id);

    @Select("SELECT * FROM knowledge_business_index WHERE console_tenant_id=#{tenant} AND status <> 'DELETED' ORDER BY id DESC")
    List<BusinessIndex> visible(String tenant);

    @Select("SELECT id FROM knowledge_business_index WHERE status='REBUILDING' ORDER BY update_time, id LIMIT 16")
    List<Long> rebuilding();

    @Update("UPDATE knowledge_business_index SET last_sync_at=CURRENT_TIMESTAMP,update_time=update_time WHERE id=#{id}")
    void synced(long id);

    @Update("UPDATE knowledge_business_index SET search_count=search_count+1, search_cost_ms=search_cost_ms+#{cost}, update_time=update_time WHERE id=#{id}")
    void searched(@Param("id") long id, @Param("cost") long cost);

    @Update("""
        UPDATE knowledge_business_index SET status='DELETED', sdk_write_enabled=0, sdk_search_enabled=0,
            collection_name=NULL, building_collection=NULL, building_config=NULL,
            text_template='', field_schema='{}', remark=NULL,
            embedding_model_instance_id=NULL, rerank_model_instance_id=NULL WHERE id=#{id}
        """)
    void retire(long id);
}
