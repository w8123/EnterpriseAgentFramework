package com.enterprise.ai.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enterprise.ai.domain.entity.FileInfo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

@Mapper
public interface FileInfoRepository extends BaseMapper<FileInfo> {
    @Select("SELECT * FROM knowledge_file_info WHERE file_id=#{fileId} FOR UPDATE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    FileInfo lockByFileId(@Param("fileId") String fileId);

    @Select({
            "<script>",
            "SELECT knowledge_base_id AS knowledgeBaseId, COUNT(*) AS fileCount",
            "FROM knowledge_file_info",
            "WHERE knowledge_base_id IN",
            "  <foreach collection='kbIds' item='id' open='(' separator=',' close=')'>",
            "    #{id}",
            "  </foreach>",
            "GROUP BY knowledge_base_id",
            "</script>"
    })
    List<KnowledgeBaseFileCount> countByKnowledgeBaseIds(@Param("kbIds") Collection<Long> kbIds);

    record KnowledgeBaseFileCount(Long knowledgeBaseId, Long fileCount) {
    }
}
