package com.enterprise.ai.model.service;

import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.model.instance.*;
import com.enterprise.ai.model.price.ModelInstancePriceMapper;
import com.fasterxml.jackson.databind.JsonNode;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import reactor.core.publisher.Flux;
import reactor.core.publisher.SignalType;

import java.math.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.Supplier;

/**
 * One receipt per upstream attempt. Never store prompts, files, URLs, credentials or provider
 * errors.
 */
@Service
public class ModelMeter {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ModelInstancePriceMapper prices;

    public ModelMeter(JdbcTemplate db, TransactionTemplate tx, ModelInstancePriceMapper prices) {
        this.db = db;
        this.tx = tx;
        this.prices = prices;
    }

    private static final java.util.regex.Pattern APPLICATION =
            java.util.regex.Pattern.compile("(?:AGENT|WORKFLOW):[A-Za-z0-9_-]{1,32}");

    public record Call(String id, String project, String alias, String source) {
        public boolean independent() {
            return project != null && APPLICATION.matcher(project).matches();
        }

        public static Call current() {
            if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a) {
                Object value = a.getRequest().getAttribute(Call.class.getName());
                if (value instanceof Call context) return context;
            }
            return new Call(UUID.randomUUID().toString(), null, null, "INTERNAL");
        }

        public static void attach(jakarta.servlet.http.HttpServletRequest req, JsonNode input) {
            String caller = req.getHeader(InternalServiceAuthHeaders.CALLER);
            String path =
                    req.getServletPath().isBlank() ? req.getRequestURI() : req.getServletPath();
            boolean sdk = path.startsWith("/internal/model/project-");
            boolean runtime = InternalServiceAuthHeaders.CALLER_RUNTIME.equals(caller);
            String source =
                    sdk
                            ? "SDK"
                            : runtime
                                    ? "RUNTIME"
                                    : InternalServiceAuthHeaders.CALLER_CONTROL.equals(caller)
                                            ? "CONSOLE"
                                            : "KNOWLEDGE";
            String project = null, alias = null, id = UUID.randomUUID().toString();
            if (input != null && (sdk || runtime)) {
                String code = input.path("projectCode").asText("");
                if (code.matches("[a-z0-9][a-z0-9_-]{0,95}")) project = code;
                if (code.contains(":")) {
                    String application = input.path("callSource").asText("");
                    boolean discovery = InternalServiceAuthHeaders.CALLER_CONTROL.equals(caller)
                            && ("/internal/model/project-embedding".equals(path)
                                || "/internal/model/project-rerank".equals(path))
                            && !input.hasNonNull("requestId") && !input.hasNonNull("modelAlias")
                            && !input.hasNonNull("fallbackModelInstanceIds");
                    if (!(runtime && !sdk || discovery) || !APPLICATION.matcher(code).matches()
                            || !code.startsWith(application + ":")) {
                        throw new IllegalArgumentException("invalid application billing scope");
                    }
                    project = code;
                    source = application;
                }
                if (sdk) {
                    String name = input.path("modelAlias").asText("");
                    if (name.matches("[a-z][a-z0-9_-]{0,63}")) alias = name;
                    String group = input.path("requestId").asText("");
                    if (group.matches("[0-9a-f-]{36}")) id = group;
                } else if (Set.of("WORKFLOW", "AGENT")
                        .contains(input.path("callSource").asText(""))) {
                    source = input.get("callSource").asText();
                }
            }
            if (path.contains("/test") || path.endsWith("/probe")) source = "PROBE";
            req.setAttribute(Call.class.getName(), new Call(id, project, alias, source));
        }
    }

    public record Limit(
            String projectCode,
            int perMinute,
            long tokensPerMinute,
            int concurrentCalls,
            long dailyCalls,
            BigDecimal monthlyBudget,
            String currency,
            String actionMode) {
        public void validate() {
            if (projectCode != null && APPLICATION.matcher(projectCode).matches() && !boundedApplication()) {
                throw new BizException(400, "独立应用需设置每分钟或每日请求上限，并开启超限拦截");
            }
            if (projectCode == null
                    || !(projectCode.matches("[a-z0-9][a-z0-9_-]{0,95}") || APPLICATION.matcher(projectCode).matches())
                    || perMinute < 0
                    || concurrentCalls < 0
                    || tokensPerMinute < 0
                    || dailyCalls < 0
                    || monthlyBudget == null
                    || monthlyBudget.signum() < 0
                    || monthlyBudget.scale() > 6
                    || monthlyBudget.precision() - monthlyBudget.scale() > 14
                    || !List.of("CNY", "USD").contains(Objects.toString(currency, ""))
                    || !List.of("WARN", "BLOCK").contains(Objects.toString(actionMode, "")))
                throw new BizException(400, "限额参数无效");
        }
        // A provider may omit token usage. Every independent call must still consume a finite allowance.
        private boolean boundedApplication() {
            return "BLOCK".equals(actionMode) && (perMinute > 0 || dailyCalls > 0);
        }
    }

    public List<Limit> limits() {
        return loadLimits("", new Object[0]);
    }

    private List<Limit> loadLimits(String suffix, Object... args) {
        return db.query(
                "SELECT"
                    + " project_code,per_minute,tokens_per_minute,concurrent_calls,daily_calls,monthly_budget,currency,action_mode"
                    + " FROM model_project_limit "
                        + suffix,
                (rs, n) ->
                        new Limit(
                                rs.getString(1),
                                rs.getInt(2),
                                rs.getLong(3),
                                rs.getInt(4),
                                rs.getLong(5),
                                rs.getBigDecimal(6),
                                rs.getString(7),
                                rs.getString(8)),
                args);
    }

    public void save(Limit limit) {
        limit.validate();
        tx.executeWithoutResult(
                s -> {
                    db.update(
                            "DELETE FROM model_project_limit WHERE project_code=?",
                            limit.projectCode);
                    db.update(
                            "INSERT INTO model_project_limit"
                                + " (project_code,per_minute,tokens_per_minute,concurrent_calls,daily_calls,monthly_budget,currency,action_mode,updated_ms)"
                                + " VALUES (?,?,?,?,?,?,?,?,?)",
                            limit.projectCode,
                            limit.perMinute,
                            limit.tokensPerMinute,
                            limit.concurrentCalls,
                            limit.dailyCalls,
                            limit.monthlyBudget,
                            limit.currency,
                            limit.actionMode,
                            System.currentTimeMillis());
                });
    }

    private static long start(LocalDate day) {
        return day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    public static final class QuotaExceeded extends BizException {
        QuotaExceeded() {
            super(429, "项目模型额度已用尽，请稍后重试或调整限额");
        }
    }

    private void check(String project, long now, Receipt receipt) {
        if (project == null) return;
        List<Limit> limits = loadLimits("WHERE project_code=? FOR UPDATE", project);
        if (APPLICATION.matcher(project).matches()) {
            if (limits.isEmpty()) throw new BizException(403, "独立应用尚未配置模型预算或调用上限");
            Limit budget = limits.get(0);
            if (!budget.boundedApplication()) {
                throw new BizException(403, "独立应用需设置每分钟或每日请求上限，并开启超限拦截");
            }
            if (budget.monthlyBudget.signum() > 0 && (!budget.currency.equals(receipt.currency)
                    || receipt.input == null || ("TOKEN".equals(receipt.unit) && receipt.output == null))) {
                throw new BizException(403, "模型单价未设置或计价币种与应用预算不一致");
            }
        }
        if (limits.isEmpty()) return;
        Limit q = limits.get(0);
        LocalDate today = LocalDate.now();
        long month = start(today.withDayOfMonth(1));
        boolean exceeded =
                Boolean.TRUE.equals(
                        db.queryForObject(
                                """
SELECT SUM(CASE WHEN started_ms>=? THEN 1 ELSE 0 END),
SUM(CASE WHEN started_ms>=? AND unit_kind='TOKEN' THEN COALESCE(input_units,0)+COALESCE(output_units,0) ELSE 0 END),
SUM(CASE WHEN call_state='RUNNING' AND started_ms>=? THEN 1 ELSE 0 END),
SUM(CASE WHEN started_ms>=? THEN 1 ELSE 0 END),
SUM(CASE WHEN started_ms>=? AND currency=? THEN estimated_cost ELSE 0 END)
FROM model_invocation WHERE project_code=? AND started_ms>=?
""",
                                (rs, i) ->
                                        (q.perMinute > 0 && rs.getLong(1) >= q.perMinute)
                                                || (q.tokensPerMinute > 0
                                                        && rs.getLong(2) >= q.tokensPerMinute)
                                                || (q.concurrentCalls > 0
                                                        && rs.getLong(3) >= q.concurrentCalls)
                                                || (q.dailyCalls > 0
                                                        && rs.getLong(4) >= q.dailyCalls)
                                                || (q.monthlyBudget.signum() > 0
                                                        && rs.getBigDecimal(5) != null
                                                        && rs.getBigDecimal(5)
                                                                        .compareTo(q.monthlyBudget)
                                                                >= 0),
                                now - 60000,
                                now - 60000,
                                now - 600000,
                                start(today),
                                month,
                                q.currency,
                                project,
                                Math.min(month, now - 600000)));
        if (exceeded && "BLOCK".equals(q.actionMode)) throw new QuotaExceeded();
        if (exceeded)
            org.slf4j.LoggerFactory.getLogger(ModelMeter.class)
                    .warn("Model quota alert project={}", project);
    }

    private record Receipt(
            String id,
            long started,
            String unit,
            BigDecimal input,
            BigDecimal output,
            String currency) {}

    private Receipt begin(ModelInstanceRuntime model, Call context, String operation) {
        long now = System.currentTimeMillis();
        String project = context.project == null ? model.getProjectCode() : context.project;
        if (context.project != null
                && model.getProjectCode() != null
                && !context.project.equals(model.getProjectCode())) {
            throw new BizException(403, "模型不在当前项目范围内");
        }
        String unit =
                switch (model.getModelType()) {
                    case "LLM" -> "TOKEN";
                    case "TTS" -> "CHARACTER";
                    case "OCR" -> "PAGE";
                    case "RERANKER" -> "DOCUMENT";
                    default -> "REQUEST";
                };
        BigDecimal in = null, out = null;
        String currency = null;
        var policy = ModelFeatures.settings(model.getDefaultOptions());
        if (policy.get("unitPrice") instanceof Number price && !unit.equals("TOKEN")) {
            in = new BigDecimal(price.toString());
            currency = Objects.toString(policy.get("currency"), "CNY");
        } else if ("TOKEN".equals(unit) && model.getId() != null) {
            var price = prices.selectById(model.getId());
            if (price != null) {
                in =
                        price.getInputPricePerMillion() == null
                                ? null
                                : price.getInputPricePerMillion().movePointLeft(6);
                out =
                        price.getOutputPricePerMillion() == null
                                ? null
                                : price.getOutputPricePerMillion().movePointLeft(6);
                currency = price.getCurrency();
            }
        }
        Receipt receipt = new Receipt(UUID.randomUUID().toString(), now, unit, in, out, currency);
        tx.executeWithoutResult(
                t -> {
                    check(project, now, receipt);
                    db.update(
                            "INSERT INTO model_invocation"
                                + " (id,request_id,instance_id,project_code,model_alias,call_source,operation_name,started_ms,call_state,unit_kind,currency,config_revision)"
                                + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                            receipt.id,
                            context.id,
                            Objects.toString(model.getId(), "draft"),
                            project,
                            context.alias,
                            context.source,
                            operation,
                            now,
                            "RUNNING",
                            unit,
                            receipt.currency,
                            model.getRevision());
                });
        return receipt;
    }

    private void finish(Receipt receipt, String state, long count, ChatResponse.Usage usage) {
        Long in =
                usage != null
                        ? Long.valueOf(usage.getPromptTokens())
                        : receipt.unit.equals("TOKEN") ? null : Long.valueOf(count);
        Long out = usage == null ? null : Long.valueOf(usage.getCompletionTokens());
        BigDecimal cost = null;
        if (in != null
                && receipt.input != null
                && (out == null || out == 0 || receipt.output != null)
                && ("OK".equals(state) || usage != null)) {
            cost = receipt.input.multiply(BigDecimal.valueOf(in));
            if (out != null && out > 0)
                cost = cost.add(receipt.output.multiply(BigDecimal.valueOf(out)));
        }
        try {
            db.update(
                    "UPDATE model_invocation SET call_state=?, latency_ms=?,"
                        + " input_units=?,output_units=?,estimated_cost=? WHERE id=?",
                    state,
                    System.currentTimeMillis() - receipt.started,
                    in,
                    out,
                    cost,
                    receipt.id);
        } catch (RuntimeException e) {
            // An accounting outage after a successful request must never trigger a second paid
            // call.
            org.slf4j.LoggerFactory.getLogger(ModelMeter.class)
                    .error("Failed to finalize model receipt id={}", receipt.id);
        }
    }

    public <T> T measure(ModelInstanceRuntime runtime, String op, long count, Supplier<T> work) {
        Receipt receipt = begin(runtime, Call.current(), op);
        try {
            T value = work.get();
            if ("PAGE".equals(receipt.unit)
                    && value instanceof JsonNode data
                    && data.path("pages").isArray()) count = Math.max(1, data.path("pages").size());
            finish(
                    receipt,
                    "OK",
                    count,
                    value instanceof ChatResponse chat ? chat.getUsage() : null);
            return value;
        } catch (RuntimeException ex) {
            finish(receipt, "FAILED", count, null);
            throw ex;
        }
    }

    public Flux<ModelStreamEvent> stream(
            ModelInstanceRuntime runtime, Call context, Flux<ModelStreamEvent> events) {
        return Flux.defer(
                () -> {
                    Receipt receipt = begin(runtime, context, "stream");
                    AtomicReference<ChatResponse.Usage> usage = new AtomicReference<>();
                    AtomicBoolean failed = new AtomicBoolean();
                    return events.doOnNext(
                                    e -> {
                                        if (e.getUsage() != null) usage.set(e.getUsage());
                                        if (ModelStreamEvent.ERROR.equals(e.getType()))
                                            failed.set(true);
                                    })
                            .doFinally(
                                    signal ->
                                            finish(
                                                    receipt,
                                                    signal == SignalType.CANCEL
                                                            ? "CANCELLED"
                                                            : failed.get()
                                                                            || signal
                                                                                    != SignalType
                                                                                            .ON_COMPLETE
                                                                    ? "FAILED"
                                                                    : "OK",
                                                    0,
                                                    usage.get()));
                });
    }

    /**
     * Use one query per batch. Old tests are invalidated by configuration or credential changes.
     */
    public Map<String, Map<String, String>> tests(Map<String,String> revisions, Map<String,Map<String,Long>> times) {
        var result = new HashMap<String, Map<String, String>>();
        var ids = new ArrayList<>(revisions.keySet());
        for (int offset = 0; offset < ids.size(); offset += 400) {
            var batch = ids.subList(offset, Math.min(offset + 400, ids.size()));
            String params = String.join(",", Collections.nCopies(batch.size(), "?"));
            db.query(
                    """
SELECT instance_id, config_revision, operation_name, call_state, started_ms FROM (
  SELECT instance_id, config_revision, operation_name, call_state, started_ms,
    ROW_NUMBER() OVER (PARTITION BY instance_id, config_revision, operation_name
                       ORDER BY started_ms DESC, id DESC) AS recency
  FROM model_invocation WHERE call_source='PROBE' AND instance_id IN (%s)
) probes WHERE recency=1
"""
                            .formatted(params),
                    rs -> {
                        String id = rs.getString(1);
                        if (Objects.equals(revisions.get(id), rs.getString(2))) {
                            result.computeIfAbsent(id, key -> new TreeMap<>())
                                    .put(rs.getString(3), rs.getString(4));
                            times.computeIfAbsent(id, key -> new TreeMap<>())
                                    .put(rs.getString(3), rs.getLong(5));
                        }
                    },
                    batch.toArray());
        }
        return result;
    }

    public List<Map<String, Object>> summary(int days) {
        return db.query(
                """
SELECT instance_id,project_code,model_alias,call_source,operation_name,unit_kind,currency,COUNT(*),
COUNT(DISTINCT request_id),SUM(CASE WHEN call_state='FAILED' THEN 1 ELSE 0 END),
SUM(input_units),SUM(output_units),SUM(estimated_cost),AVG(latency_ms),MAX(started_ms),
SUM(CASE WHEN estimated_cost IS NULL THEN 1 ELSE 0 END)
FROM model_invocation WHERE started_ms>=?
GROUP BY instance_id,project_code,model_alias,call_source,operation_name,unit_kind,currency
ORDER BY MAX(started_ms) DESC
""",
                (rs, i) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    int k = 0;
                    for (String key :
                            List.of(
                                    "instanceId",
                                    "projectCode",
                                    "alias",
                                    "source",
                                    "operation",
                                    "unit",
                                    "currency",
                                    "attempts",
                                    "requests",
                                    "failures",
                                    "input",
                                    "output",
                                    "cost",
                                    "latency",
                                    "lastCall",
                                    "unpriced")) row.put(key, rs.getObject(++k));
                    return row;
                },
                start(LocalDate.now().minusDays(Math.max(1, Math.min(90, days)) - 1)));
    }
}
