package com.enterprise.ai.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enterprise.ai.domain.entity.Chunk;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Collection;
import java.util.List;

@Mapper
public interface ChunkRepository extends BaseMapper<Chunk> {
    @Select("SELECT * FROM knowledge_chunk WHERE id=#{id} FOR UPDATE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Chunk lockById(@Param("id") Long id);

    @Select("SELECT COALESCE(SUM(hit_count), 0) FROM knowledge_chunk WHERE knowledge_base_id = #{knowledgeBaseId}")
    Long sumHitCount(@Param("knowledgeBaseId") Long knowledgeBaseId);

    @Update("UPDATE knowledge_chunk SET hit_count = COALESCE(hit_count, 0) + 1 WHERE id = #{id}")
    int incrementHitCount(@Param("id") Long id);

    @Select({
            "<script>",
            "SELECT * FROM knowledge_chunk",
            "WHERE knowledge_base_id = #{knowledgeBaseId}",
            "  AND vector_id IN",
            "  <foreach collection='vectorIds' item='vid' open='(' separator=',' close=')'>",
            "    #{vid}",
            "  </foreach>",
            "</script>"
    })
    List<Chunk> selectByKnowledgeBaseAndVectorIds(@Param("knowledgeBaseId") Long knowledgeBaseId,
                                                  @Param("vectorIds") Collection<String> vectorIds);

    @Select({
            "<script>",
            "SELECT knowledge_base_id AS knowledgeBaseId,",
            "       COUNT(*) AS chunkCount,",
            "       COALESCE(SUM(hit_count), 0) AS hitCount",
            "FROM knowledge_chunk",
            "WHERE knowledge_base_id IN",
            "  <foreach collection='kbIds' item='id' open='(' separator=',' close=')'>",
            "    #{id}",
            "  </foreach>",
            "GROUP BY knowledge_base_id",
            "</script>"
    })
    List<KnowledgeBaseChunkAggregate> aggregateByKnowledgeBaseIds(@Param("kbIds") Collection<Long> kbIds);

    record KnowledgeBaseChunkAggregate(Long knowledgeBaseId, Long chunkCount, Long hitCount) {
    }
}
