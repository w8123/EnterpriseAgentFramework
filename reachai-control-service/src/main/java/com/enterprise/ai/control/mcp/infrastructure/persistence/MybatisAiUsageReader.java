package com.enterprise.ai.control.mcp.infrastructure.persistence;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.control.mcp.application.usage.AiUsageReader;
import com.enterprise.ai.control.mcp.application.usage.UsageEvidence;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

@Repository
public class MybatisAiUsageReader implements AiUsageReader {

    /** Limit each SQL statement, never the population. */
    private static final int MAX_KEYS = 500;

    private final AiUsageMapper mapper;
    private final AiToolConnectionMapper connectionMapper;

    public MybatisAiUsageReader(AiUsageMapper mapper, AiToolConnectionMapper connectionMapper) {
        this.mapper = mapper;
        this.connectionMapper = connectionMapper;
    }

    @Override
    public List<CallRow> employeeCalls(LocalDateTime since, LocalDateTime until, String projectCode) {
        return mapper.selectEmployeeCalls(since, until, projectCode).stream()
                .map(row -> new CallRow(row.getConnectionId(), row.getProjectCode(), row.getToolName(),
                        number(row.getCalls()), number(row.getFailed()), row.getLastAt(), "assistant/tools/call".equals(row.getMethod())))
                .toList();
    }

    @Override
    public List<ApprovalRow> approvals(LocalDateTime since, LocalDateTime until, String projectCode) {
        return mapper.selectApprovals(since, until, projectCode).stream()
                .map(row -> new ApprovalRow(row.getConnectionId(), row.getBusinessUserId(), row.getAppId(),
                        row.getExternalUserId(), row.getUserName(), row.getToolKind(), row.getProjectCode(),
                        row.getSystemName(), row.getToolName(), row.getToolDescription(), row.getState(),
                        number(row.getTotal()), row.getLastAt()))
                .toList();
    }

    @Override
    public List<ConnectionRow> connections(Collection<Long> connectionIds) {
        return batches(connectionIds, ids -> connectionMapper.selectList(Wrappers.<AiToolConnectionEntity>lambdaQuery()
                        .select(AiToolConnectionEntity::getId, AiToolConnectionEntity::getBusinessUserId,
                                AiToolConnectionEntity::getTenantId, AiToolConnectionEntity::getAppId,
                                AiToolConnectionEntity::getExternalUserId, AiToolConnectionEntity::getUserName,
                                AiToolConnectionEntity::getToolKind)
                        .in(AiToolConnectionEntity::getId, ids)))
                .stream().map(row -> new ConnectionRow(row.getId(), row.getBusinessUserId(), row.getAppId(),
                        row.getExternalUserId(), row.getUserName(), row.getToolKind(), row.getTenantId())).toList();
    }

    @Override
    public long activeConnections(String projectCode) {
        return mapper.countActiveConnections(projectCode, LocalDateTime.now());
    }

    @Override
    public long capturedSkillCount(LocalDateTime since, LocalDateTime until, String projectCode) {
        return mapper.countCapturedSkills(since, until, projectCode);
    }

    @Override
    public List<SkillRow> capturedSkills(LocalDateTime since, LocalDateTime until, String projectCode, int limit) {
        return mapper.selectCapturedSkills(since, until, projectCode, Math.max(1, Math.min(limit, 50))).stream()
                .map(row -> new SkillRow(row.getSkillId(), row.getStandardName(), row.getDisplayName(),
                        row.getVersion(), row.getStatus(), row.getProjectCode(), row.getCreatedBy(),
                        row.getCreatedAt()))
                .toList();
    }

    @Override
    public List<AccountRow> accounts(Collection<AccountKey> keys) {
        return batches(keys, mapper::selectAccounts).stream()
                .map(row -> new AccountRow(row.getAppId(), row.getExternalUserId(), row.getBusinessUserId(),
                        row.getName(), row.getTenantId(), row.getGlobalUserId(), row.getBoundAt())).toList();
    }

    @Override
    public Map<Long, String> businessUserNames(Collection<Long> businessUserIds) {
        Map<Long, String> names = new HashMap<>();
        batches(businessUserIds, mapper::selectBusinessUserNames).forEach(row -> {
            if (row.getName() != null) names.put(row.getId(), row.getName());
        });
        return names;
    }

    private static <K,V> List<V> batches(Collection<K> keys, Function<List<K>, List<V>> select) {
        var distinct = keys.stream().filter(Objects::nonNull).distinct().toList();
        List<V> result = new ArrayList<>();
        for (int start = 0; start < distinct.size(); start += MAX_KEYS) {
            result.addAll(select.apply(distinct.subList(start, Math.min(distinct.size(), start + MAX_KEYS))));
        }
        return result;
    }

    private static long number(Long value) {
        return value == null ? 0 : value;
    }

    @Override
    public List<UsageEvidence.Row> evidence(UsageEvidence.Query query) {
        String method = query.kind() == UsageEvidence.Kind.ASSISTANT ? "assistant/tools/call" : "tools/call";
        return mapper.evidence(query, query.kind() == UsageEvidence.Kind.APPROVAL, method, UsageEvidence.Page.SIZE + 1)
                .stream().map(row -> new UsageEvidence.Row(row.getId(), row.getHappenedAt(), row.getProjectCode(),
                        row.getAccount(), row.getLabel(), row.getStatus(), row.getErrorCode(), row.getTraceId())).toList();
    }

}
