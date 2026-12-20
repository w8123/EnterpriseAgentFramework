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
    /** Prefer an exact phrase before the bounded candidate cut. Treat user wildcards as literal text. */
    @Select({
            "<script>",
            "SELECT * FROM knowledge_chunk WHERE knowledge_base_id = #{baseId} AND enabled = 1 AND (",
            "<foreach collection='terms' item='term' separator=' OR '>",
            "LOCATE(#{term}, LOWER(content)) &gt; 0",
            "</foreach>)",
            "ORDER BY CASE WHEN LOCATE(#{phrase}, LOWER(content)) &gt; 0 THEN 0 ELSE 1 END, id",
            "LIMIT #{limit}",
            "</script>"
    })
    List<Chunk> keywordCandidates(@Param("baseId") Long baseId, @Param("terms") List<String> terms,
                                  @Param("phrase") String phrase, @Param("limit") int limit);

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

    @Select("""
            SELECT file_id AS fileId, COUNT(*) AS totalCount,
                   SUM(CASE WHEN enabled = 1 THEN 1 ELSE 0 END) AS activeCount
              FROM knowledge_chunk
             WHERE knowledge_base_id = #{kbId}
             GROUP BY file_id
            """)
    List<FileChunkCounts> countsByFile(@Param("kbId") Long kbId);

    record FileChunkCounts(String fileId, Integer totalCount, Integer activeCount) {}

    record KnowledgeBaseChunkAggregate(Long knowledgeBaseId, Long chunkCount, Long hitCount) {
    }
}
