package com.enterprise.ai.control.mcp.application.usage;

import com.enterprise.ai.control.mcp.application.port.McpEmployeeAccessRepository;
import com.enterprise.ai.control.mcp.application.port.McpPublicationRepository;
import com.enterprise.ai.control.mcp.application.usage.AiUsageReader.AccountKey;
import com.enterprise.ai.control.mcp.application.usage.AiUsageReader.AccountRow;
import com.enterprise.ai.control.mcp.application.usage.AiUsageReader.ConnectionRow;
import com.enterprise.ai.control.mcp.application.usage.EmbedUsageSource.EmbedUserRow;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 「AI 使用情况」: who used AI, with which tool (the embedded chat or their own Claude Code / Codex), what they did
 * in which business system, and how their write requests were decided. Read-only; no request or response bodies.
 */
@Service
public class AiUsageService {

    private static final Logger log = LoggerFactory.getLogger(AiUsageService.class);

    public static final String CHANNEL_EMBED = "EMBED";
    static final List<String> CHANNELS = List.of(CHANNEL_EMBED, "CLAUDE_CODE", "CODEX", "OTHER");
    static final int MAX_OPERATIONS = 20;
    static final int MAX_PERSON_OPERATIONS = 5;
    static final int MAX_SKILLS = 10;

    private final AiUsageReader reader;
    private final EmbedUsageSource embedSource;
    private final McpEmployeeAccessRepository accessRepository;
    private final McpPublicationRepository publicationRepository;

    public AiUsageService(AiUsageReader reader,
                          EmbedUsageSource embedSource,
                          McpEmployeeAccessRepository accessRepository,
                          McpPublicationRepository publicationRepository) {
        this.reader = reader;
        this.embedSource = embedSource;
        this.accessRepository = accessRepository;
        this.publicationRepository = publicationRepository;
    }

    /** Lightweight range bootstrap when entering costs or activity directly. No usage rows are fetched. */
    public Range range(UsageWindow window, Predicate<String> mayListProject, List<SystemOption> registeredSystems) {
        Map<String, String> names = new LinkedHashMap<>();
        if (registeredSystems != null) {
            for (var opt : registeredSystems) {
                if (opt != null && StringUtils.hasText(opt.projectCode()) && mayListProject.test(opt.projectCode())) {
                    String code = opt.projectCode().trim();
                    names.putIfAbsent(code, StringUtils.hasText(opt.name()) ? opt.name().trim() : code);
                }
            }
        }
        for (var access : accessRepository.findEnabled()) {
            if (mayListProject.test(access.projectCode())) {
                names.put(access.projectCode(), access.label());
            }
        }
        var options = names.entrySet().stream()
                .map(entry -> new SystemOption(entry.getKey(), entry.getValue()))
                .sorted(java.util.Comparator.comparing(SystemOption::projectCode))
                .toList();
        return new Range(window.asOf(), options);
    }

    public record Range(long asOf, List<SystemOption> systems) {}

    public Report report(Integer days, String projectCode, boolean includeEmbed, Predicate<String> mayListProject,
                         List<SystemOption> registeredSystems) {
        return query(UsageWindow.of(days, projectCode, null), includeEmbed, mayListProject,
                UsageQuery.platformReport(), registeredSystems);
    }

    public Report query(UsageWindow window, boolean includeEmbed, Predicate<String> mayListProject, UsageQuery query,
                        List<SystemOption> registeredSystems) {
        String project = window.project();
        var usage = new UsageAggregation(window, query);
        if (registeredSystems != null) {
            for (var opt : registeredSystems) {
                if (opt != null && StringUtils.hasText(opt.projectCode()) && mayListProject.test(opt.projectCode())) {
                    String code = opt.projectCode().trim();
                    usage.systemNames.putIfAbsent(code, StringUtils.hasText(opt.name()) ? opt.name().trim() : code);
                }
            }
        }
        Map<String, Long> publications = new LinkedHashMap<>();
        for (var access : accessRepository.findEnabled()) {
            if (!mayListProject.test(access.projectCode())) continue;
            usage.systemNames.put(access.projectCode(), access.label());
            if (project == null || project.equals(access.projectCode())) {
                publications.put(access.projectCode(), access.publicationId());
            }
        }

        var calls = reader.employeeCalls(window.since(), window.until(), project);
        var approvals = reader.approvals(window.since(), window.until(), project);
        Set<Long> ids = new HashSet<>();
        calls.forEach(row -> addIfPresent(ids, row.connectionId()));
        approvals.forEach(row -> addIfPresent(ids, row.connectionId()));
        Map<Long, ConnectionRow> connections = new HashMap<>();
        if (!ids.isEmpty()) reader.connections(ids).forEach(row -> connections.put(row.id(), row));
        calls.forEach(row -> usage.call(row, connections.get(row.connectionId())));
        approvals.forEach(row -> usage.approval(row, connections.get(row.connectionId())));

        List<EmbedUserRow> embedRows = List.of();
        String notice = null;
        if (!includeEmbed) {
            notice = "你没有查看运行记录的权限，当前统计不含业务系统内对话。";
        } else {
            try {
                embedRows = embedSource.embedUsers(project, window.days(), window.asOf());
            } catch (RuntimeException failure) {
                log.warn("[AiUsage] embedded chat usage unavailable: {}", failure.getClass().getSimpleName());
                notice = "暂时读不到业务系统内对话，人数和趋势仅含可用来源。";
            }
        }
        if (!embedRows.isEmpty()) {
            Map<AccountKey, AccountRow> accounts = new HashMap<>();
            reader.accounts(embedRows.stream().map(EmbedUserRow::key).distinct().toList())
                    .forEach(row -> accounts.put(row.key(), row));
            embedRows.forEach(row -> usage.chat(row, AccountRow.resolve(accounts, row.key(), row.globalUserId(), row.lastAt())));
        }

        if (query.people() || query.operations()) {
            var relevant = publications.entrySet().stream().filter(e -> usage.hasOperations(e.getKey()))
                    .map(Map.Entry::getValue).distinct().toList();
            try {
                Map<Long, List<McpToolProjection>> tools = new HashMap<>();
                publicationRepository.currentRevisions(relevant).forEach(rev -> tools.put(rev.publicationId(), rev.tools()));
                publications.forEach((code, id) -> usage.tools.put(code, tools.getOrDefault(id, List.of())));
            } catch (RuntimeException failure) {
                log.warn("[AiUsage] could not load operation labels: {}", failure.getClass().getSimpleName());
            }
        }
        return usage.result(reader, mayListProject, notice);
    }

    static String describe(List<McpToolProjection> tools, String toolName) {
        if (tools == null || toolName == null) {
            return null;
        }
        return tools.stream()
                .filter(tool -> toolName.equals(tool.name()) || toolName.equals(tool.sourceRef()))
                .map(McpToolProjection::description)
                .filter(StringUtils::hasText)
                .map(description -> firstSentence(description.trim()))
                .findFirst()
                .orElse(null);
    }

    /** Tool descriptions are written for AI tools and can run long; the first clause is the human label. */
    static String firstSentence(String description) {
        int end = description.length();
        for (String stop : List.of("。", "\n", "；", ". ")) {
            int at = description.indexOf(stop);
            if (at > 0 && at < end) {
                end = at;
            }
        }
        String head = description.substring(0, end).trim();
        return head.length() > 40 ? head.substring(0, 40) + "…" : head;
    }

    private static final String ASSISTANT_TOOL_KIND = "ASSISTANT";

    static String channel(String toolKind) {
        if (toolKind == null) {
            return "OTHER";
        }
        String normalized = toolKind.trim().toUpperCase(java.util.Locale.ROOT);
        if (ASSISTANT_TOOL_KIND.equals(normalized)) {
            // The assistant inside the business system acted for the employee: that is the in-system conversation.
            return CHANNEL_EMBED;
        }
        return CHANNELS.contains(normalized) && !CHANNEL_EMBED.equals(normalized) ? normalized : "OTHER";
    }

    private static <T> void addIfPresent(Set<T> target, T value) {
        if (value != null) {
            target.add(value);
        }
    }

    // ---- views -------------------------------------------------------------------------------

    public record Report(int days, LocalDateTime since, String projectCode, Summary summary,
                         List<Channel> channels, List<Person> people, List<Operation> operations,
                         List<Skill> skills, List<SystemOption> systems,
                         boolean embedIncluded, String embedNotice, long asOf, long peopleTotal,
                         long operationsTotal, List<Day> trend, List<SystemUsage> systemUsage, Outcomes outcomes,
                         long unlinkedAccounts, long unattributedCalls, long assistantCalls, long assistantFailed) {
    }

    public record Summary(long activePeople, long embedRuns, long embedSessions, long toolCalls,
                          long toolFailedCalls, long activeConnections, ApprovalCounts approvals,
                          long capturedSkills) {
    }

    /** {@code pending} also counts approvals that are executing right now. */
    public record ApprovalCounts(long submitted, long succeeded, long failed, long rejected, long pending,
                                 long expired) {
    }

    /** channel: EMBED (the business system's own AI chat), CLAUDE_CODE, CODEX or OTHER. */
    public record Channel(String channel, long people, long uses, long failed, ApprovalCounts approvals) {
    }

    public record Person(String key, String name, Long businessUserId, List<String> accounts,
                         List<String> channels, List<String> systems, List<Long> connectionIds,
                         long embedRuns, long embedSessions, long embedFailed, long toolCalls, long toolFailed,
                         ApprovalCounts approvals, LocalDateTime lastActiveAt, List<Operation> topOperations,
                         int activeDays, List<ChatAccount> chatAccounts, Outcomes outcomes,
                         long assistantCalls, long assistantFailed) {
    }

    /** label: what the operation does in words (the tool's description), falling back to the tool name. */
    public record Operation(String projectCode, String systemName, String toolName, String label, long calls,
                            long failed, long writes, long people, long assistantCalls, long assistantFailed,
                            ApprovalCounts approvals) {
    }

    public record Skill(Long skillId, String name, String displayName, String version, String status,
                        String projectCode, String systemName, String createdBy, LocalDateTime createdAt) {
    }

    public record ChatAccount(String tenantId, String appId, String externalUserId, String globalUserId, String projectCode) {}
    public record Day(java.time.LocalDate day, long people, long runs, long calls, long chatFailures, long callFailures) {}
    public record Outcomes(long completed, long failed, long timedOut, long cancelled, long suspended, long running) {}
    public record SystemUsage(String projectCode, String name, long people, long runs, long calls, long chatFailures,
                              long callFailures, long assistantCalls, long assistantFailed, ApprovalCounts approvals) {}
    public record SystemOption(String projectCode, String name) {
    }

    public UsageEvidence.Page evidence(UsageEvidence.Query query, String tenantId, String appId, String userId, String globalId) {
        var rows = query.kind() == UsageEvidence.Kind.CHAT
                ? embedSource.runs(query, tenantId, appId, userId, globalId) : reader.evidence(query);
        return UsageEvidence.Page.from(rows, query.offset());
    }

}
