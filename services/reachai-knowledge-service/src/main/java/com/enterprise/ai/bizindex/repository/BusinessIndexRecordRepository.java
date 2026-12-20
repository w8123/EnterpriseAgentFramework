package com.enterprise.ai.bizindex.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enterprise.ai.bizindex.domain.entity.BusinessIndexRecord;
import lombok.Data;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

@Mapper
public interface BusinessIndexRecordRepository extends BaseMapper<BusinessIndexRecord> {

    @Select("<script>"
            + "SELECT index_code AS indexCode, COUNT(*) AS recordCount "
            + "FROM knowledge_business_index_record "
            + "WHERE index_code IN "
            + "<foreach item='code' collection='indexCodes' open='(' separator=',' close=')'>#{code}</foreach> "
            + "GROUP BY index_code"
            + "</script>")
    List<IndexRecordCountRow> countByIndexCodes(@Param("indexCodes") Collection<String> indexCodes);

    @Data
    class IndexRecordCountRow {
        private String indexCode;
        private Long recordCount;
    }
}
