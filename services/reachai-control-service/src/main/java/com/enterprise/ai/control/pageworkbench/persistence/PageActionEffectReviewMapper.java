package com.enterprise.ai.control.pageworkbench.persistence;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface PageActionEffectReviewMapper extends BaseMapper<PageActionEffectReviewEntity> {
    /** Console includes revoked and stale approvals. Discovery below still only exposes valid read/draft candidates. */
    @org.apache.ibatis.annotations.Select("""
            SELECT r.*, g.revision AS current_revision
              FROM control_page_action_effect_review r
              JOIN (SELECT action_id, MAX(id) AS latest_id FROM control_page_action_effect_review
                     WHERE project_code=#{projectCode} GROUP BY action_id) last_review
                ON r.id=last_review.latest_id AND r.action_id=last_review.action_id
              LEFT JOIN control_page_action_effect_generation g ON g.action_id=r.action_id AND g.page_id=r.page_id
             WHERE r.project_code=#{projectCode}
            """)
    java.util.List<PageActionEffectReviewEntity> latestForProject(
            @org.apache.ibatis.annotations.Param("projectCode") String projectCode);

    @org.apache.ibatis.annotations.Select("""
            SELECT r.* FROM control_page_action_effect_review r
            JOIN control_page_action_effect_generation g
              ON g.action_id=r.action_id AND g.page_id=r.page_id AND g.revision=r.revision
            WHERE r.project_code=#{projectCode} AND r.decision='APPROVED'
              AND r.effect IN ('PAGE_LOCAL_DRAFT','PAGE_READ')
            """)
    java.util.List<PageActionEffectReviewEntity> currentForProject(
            @org.apache.ibatis.annotations.Param("projectCode") String projectCode);
}
