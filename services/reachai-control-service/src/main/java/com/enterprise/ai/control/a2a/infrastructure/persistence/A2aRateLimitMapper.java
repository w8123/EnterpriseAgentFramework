package com.enterprise.ai.control.a2a.infrastructure.persistence;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;

@Mapper
public interface A2aRateLimitMapper {

    @Insert(databaseId = "dm", value = """
            MERGE INTO control_a2a_rate_limit_window dst
            USING (SELECT #{principalId} AS principal_id,
                          #{publicationId} AS publication_id,
                          #{windowStart} AS window_start,
                          1 AS request_count FROM dual) src
            ON (dst.principal_id = src.principal_id AND dst.publication_id = src.publication_id AND dst.window_start = src.window_start)
            WHEN MATCHED THEN UPDATE SET
                request_count = dst.request_count + 1
            WHEN NOT MATCHED THEN INSERT (principal_id, publication_id, window_start, request_count)
                VALUES (src.principal_id, src.publication_id, src.window_start, src.request_count)
            """)
    @Insert("""
            INSERT INTO control_a2a_rate_limit_window
                (principal_id, publication_id, window_start, request_count)
            VALUES (#{principalId}, #{publicationId}, #{windowStart}, 1)
            ON DUPLICATE KEY UPDATE request_count = request_count + 1
            """)
    int increment(
            @Param("principalId") long principalId,
            @Param("publicationId") long publicationId,
            @Param("windowStart") LocalDateTime windowStart);

    @Select("""
            SELECT request_count FROM control_a2a_rate_limit_window
            WHERE principal_id = #{principalId}
              AND publication_id = #{publicationId}
              AND window_start = #{windowStart}
            """)
    Integer current(
            @Param("principalId") long principalId,
            @Param("publicationId") long publicationId,
            @Param("windowStart") LocalDateTime windowStart);

    @Delete("DELETE FROM control_a2a_rate_limit_window WHERE window_start < #{cutoff}")
    int deleteBefore(@Param("cutoff") LocalDateTime cutoff);
}
