package com.enterprise.ai.control.mcp.application.usage;

import com.enterprise.ai.control.mcp.application.usage.AiUsageReader.*;
import com.enterprise.ai.control.mcp.application.usage.AiUsageService.*;
import com.enterprise.ai.control.mcp.application.usage.EmbedUsageSource.EmbedUserRow;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static com.enterprise.ai.control.mcp.application.usage.AiUsageService.*;

/** Request-local cross-source reduction. Scope and identity are applied before any sorting or paging. */
final class UsageAggregation {
    final Map<String, String> systemNames = new LinkedHashMap<>();
    final Map<String, List<McpToolProjection>> tools = new HashMap<>();
    private final UsageWindow window;
    private final UsageQuery query;
    private final UsageMetrics totals = new UsageMetrics();
    private final Map<String, Employee> people = new HashMap<>();
    private final Map<String, Bucket> channels = new LinkedHashMap<>();
    private final Map<String, Bucket> systems = new LinkedHashMap<>();
    private final Map<LocalDate, Bucket> days = new TreeMap<>();
    private final Map<Action, Bucket> actions = new HashMap<>();
    private final Map<Action, String> descriptions = new HashMap<>();
    private final Set<String> projectsWithActions = new HashSet<>();
    private long unattributedCalls;

    UsageAggregation(UsageWindow window, UsageQuery query) {
        this.window = window;
        this.query = query;
        CHANNELS.forEach(channel -> channels.put(channel, new Bucket()));
        window.since().toLocalDate().datesUntil(window.until().toLocalDate().plusDays(1))
                .forEach(day -> days.put(day, new Bucket()));
    }

    boolean hasOperations(String project) { return projectsWithActions.contains(project); }

    void call(CallRow row, ConnectionRow connection) {
        Employee employee = null;
        if (connection != null) {
            employee = person(connection.businessUserId(), new AccountKey(connection.tenantId(),
                    connection.appId(), connection.externalUserId()), null, connection.userName());
            employee.connections.add(connection.id());
        } else {
            unattributedCalls += row.calls();
        }
        String origin = row.assistant() ? CHANNEL_EMBED : channel(connection == null ? null : connection.toolKind());
        add(employee, origin, row.projectCode(), row.lastAt(), new Action(row.projectCode(), row.toolName()), m -> m.add(row));
    }

    void approval(ApprovalRow row, ConnectionRow connection) {
        AccountKey key = new AccountKey(connection == null ? null : connection.tenantId(),
                row.appId() == null && connection != null ? connection.appId() : row.appId(), row.externalUserId());
        Employee employee = person(row.businessUserId(), key, null, row.userName());
        if (row.connectionId() != null) employee.connections.add(row.connectionId());
        var action = new Action(row.projectCode(), row.toolName());
        if (row.toolDescription() != null && !row.toolDescription().isBlank()) {
            descriptions.putIfAbsent(action, firstSentence(row.toolDescription().trim()));
        }
        if (row.systemName() != null) systemNames.putIfAbsent(row.projectCode(), row.systemName());
        add(employee, channel(row.toolKind()), row.projectCode(), row.lastAt(), action, m -> m.add(row));
    }

    void chat(EmbedUserRow row, AccountRow bound) {
        Employee employee = person(bound == null ? null : bound.businessUserId(), row.key(), row.globalUserId(),
                bound == null ? null : bound.name());
        employee.chats.add(new ChatAccount(row.key().tenantId(), row.key().appId(), row.externalUserId(),
                row.globalUserId(), row.projectCode()));
        add(employee, CHANNEL_EMBED, row.projectCode(), row.lastAt(), null, m -> m.add(row));
    }

    private Employee person(Long id, AccountKey account, String global, String name) {
        String key = id == null ? account.fallback(global) : "u:" + id;
        var employee = people.computeIfAbsent(key, k -> new Employee(k, id));
        if (employee.name == null && name != null && !name.isBlank()) employee.name = name.trim();
        if (account.externalUserId() != null) {
            String app = account.appId() == null ? "" : account.appId() + " · ";
            String tenant = "default".equals(account.tenantId()) ? "" : account.tenantId() + " / ";
            employee.accounts.add(tenant + app + account.externalUserId());
        }
        return employee;
    }

    private void add(Employee person, String origin, String project, LocalDateTime at, Action action,
                     Consumer<UsageMetrics> event) {
        event.accept(totals);
        channels.get(origin).include(person, event);
        systems.computeIfAbsent(project, ignored -> new Bucket()).include(person, event);
        if (at != null && days.containsKey(at.toLocalDate())) days.get(at.toLocalDate()).include(person, event);
        if (action != null) {
            projectsWithActions.add(project);
            if (query.operations()) actions.computeIfAbsent(action, ignored -> new Bucket()).include(person, event);
        }
        if (person == null) return;
        person.channels.add(origin);
        if (project != null) person.systems.add(project);
        if (at != null) {
            person.dates.add(at.toLocalDate());
            if (person.last == null || at.isAfter(person.last)) person.last = at;
        }
        event.accept(person);
        if (query.people() && action != null) {
            person.actions.computeIfAbsent(action, ignored -> new Bucket()).include(person, event);
        }
    }

    Report result(AiUsageReader reader, Predicate<String> permitted, String notice) {
        var channelRows = channels.entrySet().stream().map(e -> {
            Bucket b = e.getValue();
            boolean embed = CHANNEL_EMBED.equals(e.getKey());
            return new Channel(e.getKey(), b.people.size(), embed ? b.runs : b.calls,
                    embed ? b.chatFailures : b.callFailures, b.approvals());
        }).toList();
        var timeline = days.entrySet().stream().map(e -> {
            Bucket b = e.getValue();
            return new Day(e.getKey(), b.people.size(), b.runs, b.calls, b.chatFailures, b.callFailures);
        }).toList();
        var bySystem = systems.entrySet().stream().map(e -> {
            Bucket b = e.getValue();
            return new SystemUsage(e.getKey(), systemName(e.getKey()), b.people.size(), b.runs, b.calls,
                    b.chatFailures, b.callFailures, b.assistantCalls, b.assistantFailures, b.approvals());
        }).sorted(Comparator.comparingLong(SystemUsage::people).reversed().thenComparing(SystemUsage::name)).toList();
        var options = Stream.concat(systemNames.keySet().stream(), systems.keySet().stream())
                .filter(Objects::nonNull).distinct().filter(permitted).sorted()
                .map(code -> new SystemOption(code, systemName(code))).toList();

        List<Employee> matches = query.people() ? employees(reader) : List.of();
        var rows = matches.stream().skip(query.offset(matches.size())).limit(query.size()).map(this::personView).toList();
        List<Operation> operations = operationRows(actions).filter(row -> !query.operations() || query.keyword().isEmpty()
                || query.matches(row.label()) || query.matches(row.toolName()) || query.matches(row.systemName())).toList();
        var page = operations.stream().skip(query.offset(operations.size()))
                .limit(query.platform() ? MAX_OPERATIONS : query.size()).toList();
        var skills = query.skills() ? reader.capturedSkills(window.since(), window.until(), window.project(), MAX_SKILLS).stream()
                .map(row -> new Skill(row.skillId(), row.standardName(), row.displayName(), row.version(), row.status(),
                        row.projectCode(), systemName(row.projectCode()), row.createdBy(), row.createdAt())).toList() : List.<Skill>of();
        var summary = new Summary(people.size(), totals.runs, totals.sessions, totals.calls, totals.callFailures,
                reader.activeConnections(window.project()), totals.approvals(),
                query.skills() ? reader.capturedSkillCount(window.since(), window.until(), window.project()) : 0);
        return new Report(window.days(), window.since(), window.project(), summary, channelRows, rows, page, skills,
                options, notice == null, notice, window.asOf(), query.people() ? matches.size() : people.size(),
                operations.size(), timeline, bySystem, totals.outcomes(), people.values().stream().filter(e -> e.id == null).count(),
                unattributedCalls, totals.assistantCalls, totals.assistantFailures);
    }

    private String systemName(String code) {
        return code == null ? "未归属业务系统" : systemNames.getOrDefault(code, code);
    }

    private List<Employee> employees(AiUsageReader reader) {
        var ids = people.values().stream().map(person -> person.id).filter(Objects::nonNull).distinct().toList();
        Map<Long, String> names = ids.isEmpty() ? Map.of() : reader.businessUserNames(ids);
        for (var employee : people.values()) {
            String name = employee.id == null ? null : names.get(employee.id);
            if (name != null && !name.isBlank()) employee.name = name;
            if (employee.name == null) employee.name = employee.accounts.stream().findFirst().orElse("未关联账号");
        }
        return people.values().stream().filter(e -> query.channel().isEmpty() || e.channels.contains(query.channel()))
                .filter(e -> query.keyword().isEmpty() || query.matches(e.name) || e.accounts.stream().anyMatch(query::matches)
                        || e.systems.stream().anyMatch(code -> query.matches(code) || query.matches(systemName(code))))
                .sorted(Comparator.comparingLong((Employee e) -> e.score(query.sort())).reversed()
                        .thenComparing(e -> e.last, Comparator.nullsLast(Comparator.reverseOrder())).thenComparing(e -> e.key))
                .toList();
    }

    private Person personView(Employee e) {
        return new Person(e.key, e.name, e.id, List.copyOf(e.accounts), CHANNELS.stream().filter(e.channels::contains).toList(),
                e.systems.stream().map(this::systemName).distinct().toList(), List.copyOf(e.connections),
                e.runs, e.sessions, e.chatFailures, e.calls, e.callFailures, e.approvals(), e.last,
                operationRows(e.actions).limit(MAX_PERSON_OPERATIONS).toList(), e.dates.size(), List.copyOf(e.chats),
                e.outcomes(), e.assistantCalls, e.assistantFailures);
    }

    private Stream<Operation> operationRows(Map<Action, Bucket> source) {
        return source.entrySet().stream().map(e -> {
            Action action = e.getKey();
            Bucket b = e.getValue();
            String description = describe(tools.get(action.project()), action.tool());
            String label = descriptions.getOrDefault(action, description != null ? description : action.tool());
            return new Operation(action.project(), systemName(action.project()), action.tool(), label,
                    b.calls, b.callFailures, b.approvals().submitted(), b.people.size(), b.assistantCalls, b.assistantFailures, b.approvals());
        }).sorted(Comparator.comparingLong((Operation op) -> "failed".equals(query.sort())
                ? op.failed() + op.assistantFailed() + op.approvals().failed() : op.calls() + op.assistantCalls()).reversed()
                .thenComparing(Operation::toolName).thenComparing(op -> Objects.toString(op.projectCode(), "")));
    }

    private record Action(String project, String tool) {}

    private static final class Bucket extends UsageMetrics {
        final Set<String> people = new HashSet<>();
        void include(Employee person, Consumer<UsageMetrics> event) {
            if (person != null) people.add(person.key);
            event.accept(this);
        }
    }

    private static final class Employee extends UsageMetrics {
        final String key;
        final Long id;
        String name;
        LocalDateTime last;
        final Set<String> accounts = new TreeSet<>(), systems = new TreeSet<>(), channels = new HashSet<>();
        final Set<Long> connections = new TreeSet<>();
        final Set<LocalDate> dates = new HashSet<>();
        final Set<ChatAccount> chats = new LinkedHashSet<>();
        final Map<Action, Bucket> actions = new HashMap<>();

        Employee(String key, Long id) { this.key = key; this.id = id; }

        long score(String sort) {
            return switch (sort) {
                case "embed" -> runs;
                case "calls" -> calls;
                case "failed" -> callFailures + chatFailures + assistantFailures + approvals().failed();
                case "pending" -> approvals().pending();
                case "activity", "days" -> dates.size();
                default -> 0;
            };
        }
    }
}
