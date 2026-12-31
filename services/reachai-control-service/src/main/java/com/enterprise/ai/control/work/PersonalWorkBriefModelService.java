package com.enterprise.ai.control.work;

import com.enterprise.ai.control.client.model.ControlModelCatalogClient;
import com.enterprise.ai.control.client.model.ControlModelChatClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;

/** Opt-in only. The model can choose and order local clauses, never supply prose, links or counts. */
@Service
public class PersonalWorkBriefModelService {
    public record Option(String id, String name) {}
    public record Suggestion(boolean generated, String advice, List<String> order, String reason) {}

    private static final String INSTRUCTION = """
            根据四个独立计数给工作简报排优先级。todo 是当前待处理，report 是全部未读汇报，
            follow 是当前跟进，done 是所选日期更新且已结束的工作。各项可能重叠，不要把数字相加。
            对每个非零分类，恰好选一个给定的建议代码，按建议处理顺序排列。待处理非零时必须排第一。
            结合数量选择逐项核对、批量整理或复核结果。不得加入未给出的类别或建议。
            只返回一维 JSON 字符串数组，元素为所选代码，不要输出解释、数字、对象或代码围栏。
            """;
    private static final Suggestion BUSY = fallback("正在整理其他简报，请稍后再试。");
    private static final Suggestion UNAVAILABLE = fallback("暂时无法使用所选模型，已保留原简报。");
    private static final Suggestion INVALID = fallback("模型返回的建议无法核实，已保留原简报。");
    private final ResourceAccessService resources;
    private final ControlModelCatalogClient catalog;
    private final ControlModelChatClient chat;
    private final ObjectReader reader;
    private final LongSupplier clock;
    private final long timeoutMillis;
    private final Map<Long, Long> cooldown = new HashMap<>();
    // No queue. A provider ignoring interruption still occupies its slot until the request actually ends.
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, 4, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), task -> {
                Thread thread = new Thread(task, "personal-work-brief");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());

    @Autowired
    public PersonalWorkBriefModelService(ResourceAccessService resources, ControlModelCatalogClient catalog,
                                         ControlModelChatClient chat, ObjectMapper json) {
        this(resources, catalog, chat, json, System::currentTimeMillis, 12_000);
    }

    PersonalWorkBriefModelService(ResourceAccessService resources, ControlModelCatalogClient catalog,
                                   ControlModelChatClient chat, ObjectMapper json, LongSupplier clock, long timeoutMillis) {
        this.resources = resources;
        this.catalog = catalog;
        this.chat = chat;
        this.reader = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.clock = clock;
        this.timeoutMillis = timeoutMillis;
    }

    @PreDestroy
    void close() {
        workers.shutdownNow();
    }

    /** Same independent-resource USE boundary as the existing model picker. Never return provider settings. */
    public List<Option> options(PlatformAuthenticatedSession actor) {
        return this.<List<Option>>limited(() -> {
            Set<String> usable = resources.allowedIds(actor, "MODEL", "USE");
            if (usable.isEmpty() || Thread.currentThread().isInterrupted()) return List.of();
            Object data = data(catalog.list(null, "LLM", null));
            if (!(data instanceof List<?> items)) return List.of();
            Map<String, Option> options = new LinkedHashMap<>();
            for (Object item : items) {
                if (!(item instanceof Map<?, ?> model) || !(model.get("id") instanceof String id)
                        || !validId(id) || !usable.contains(id) || !eligible(model, id)) continue;
                String label = model.get("name") instanceof String name && !name.isBlank() ? name.strip() : id;
                options.put(id, new Option(id, label));
            }
            return options.values().stream().sorted(Comparator.comparing(Option::name).thenComparing(Option::id)).toList();
        }, 3_000, List.of(), List.of(), List.of());
    }

    public Suggestion suggest(PlatformAuthenticatedSession actor, String modelInstanceId,
                              int todo, int unread, int follow, int done) {
        if (actor == null || actor.user() == null || actor.user().getId() == null || !validId(modelInstanceId)) {
            return UNAVAILABLE;
        }
        if (todo < 0 || unread < 0 || follow < 0 || done < 0 || (todo == 0 && unread == 0 && follow == 0 && done == 0)) {
            return fallback("当前没有需要整理的工作。");
        }
        var counts = Map.of("todo", todo, "report", unread, "follow", follow, "done", done);
        long deadline = clock.getAsLong() + timeoutMillis;
        return limited(() -> {
            long user = actor.user().getId();
            if (!acquire(user)) return fallback("刚刚已请求整理，请等 30 秒再试。");
            try {
                if (!resources.allows(actor, "MODEL", modelInstanceId, "USE")) return UNAVAILABLE;
                Object item = data(catalog.get(modelInstanceId));
                if (!(item instanceof Map<?, ?> model) || !eligible(model, modelInstanceId)
                        || !resources.allows(actor, "MODEL", modelInstanceId, "USE")
                        || Thread.currentThread().isInterrupted() || clock.getAsLong() >= deadline) return UNAVAILABLE;
                return request(modelInstanceId, counts);
            } finally {
                release(user);
            }
        }, timeoutMillis, BUSY, fallback("整理超时，已保留原简报。"), UNAVAILABLE);
    }

    private static boolean validId(String id) {
        return id != null && id.matches("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}");
    }

    private static boolean eligible(Map<?, ?> model, String id) {
        if (!id.equals(model.get("id")) || !"LLM".equals(model.get("modelType"))
                || !"ACTIVE".equals(model.get("status"))) return false;
        if (!model.containsKey("projectCode")) return false;
        if (model.get("projectCode") != null && !(model.get("projectCode") instanceof String p && p.isBlank())) return false;
        // /model/chat also follows instance defaults. Never silently switch away from the selected model.
        if (model.get("defaultOptions") == null) return true;
        if (!(model.get("defaultOptions") instanceof Map<?, ?> defaults)) return false;
        Object alternatives = defaults.get("fallbackInstanceIds");
        return alternatives == null || alternatives instanceof List<?> list && list.isEmpty();
    }

    private static Object data(ResponseEntity<Map<String, Object>> response) {
        if (response == null || !response.getStatusCode().is2xxSuccessful() || response.getBody() == null) return null;
        Object code = response.getBody().get("code");
        return Integer.valueOf(200).equals(code) ? response.getBody().get("data") : null;
    }

    private record Clause(String category, int minimum, String key, String sentence) {}
    private static final List<Clause> CLAUSES = List.of(
            new Clause("todo", 1, "CHECK", "有 %d 项待处理，先核对每项请求的来源和影响，再作决定"),
            new Clause("todo", 2, "TRIAGE", "将 %d 项待办按是否需要补充信息分开，优先处理依据齐全的事项"),
            new Clause("report", 1, "RESULTS", "查看 %d 份未读汇报，核对结果是否符合预期"),
            new Clause("report", 2, "GROUP", "把 %d 份未读汇报按来源分组，找出需要继续跟进的变化"),
            new Clause("follow", 1, "PROGRESS", "打开 %d 项跟进中的工作，核对最新进展和下一步由谁处理"),
            new Clause("follow", 2, "BLOCKERS", "在 %d 项跟进中查找仍需补充信息的工作，避免重复发起"),
            new Clause("done", 1, "OUTCOME", "复核所选日期有更新的 %d 项已结束工作，区分已结束和已成功"),
            new Clause("done", 2, "REVIEW", "按处理结果回看所选日期有更新的 %d 项已结束工作，找出可能需要复查的事项"));

    private Suggestion request(String id, Map<String, Integer> counts) {
        var choices = new LinkedHashMap<String, Clause>();
        StringBuilder prompt = new StringBuilder();
        for (String category : List.of("todo", "report", "follow", "done")) {
            int count = counts.get(category);
            prompt.append(category).append('=').append(count).append('\n');
            for (Clause clause : CLAUSES) {
                if (!category.equals(clause.category()) || count < clause.minimum()) continue;
                choices.put(clause.key(), clause);
                prompt.append(clause.key()).append(' ').append(clause.sentence().formatted(count)).append('\n');
            }
        }
        var response = chat.chat(new ControlModelChatClient.ChatRequest(id, List.of(
                new ControlModelChatClient.ChatMessage("system", INSTRUCTION),
                new ControlModelChatClient.ChatMessage("user", prompt.toString())), Map.of("max_tokens", 256)));
        if (response == null || response.getCode() != 200 || response.getData() == null) return UNAVAILABLE;
        String raw = response.getData().content();
        if (raw == null || raw.isBlank() || raw.length() > 512) return INVALID;
        JsonNode plan;
        try {
            plan = reader.readTree(raw);
        } catch (java.io.IOException malformed) {
            return INVALID;
        }
        long categories = counts.values().stream().filter(n -> n > 0).count();
        if (plan == null || !plan.isArray() || plan.size() != categories) return INVALID;
        List<String> order = new ArrayList<>();
        List<String> text = new ArrayList<>();
        for (JsonNode cell : plan) {
            Clause clause = cell.isTextual() ? choices.get(cell.textValue()) : null;
            if (clause == null || order.contains(clause.category())) return INVALID;
            order.add(clause.category());
            text.add(clause.sentence().formatted(counts.get(clause.category())));
        }
        if (counts.get("todo") > 0 && !"todo".equals(order.get(0))) return INVALID;
        return new Suggestion(true, String.join("。", text) + "。", List.copyOf(order), null);
    }

    private static Suggestion fallback(String reason) {
        return new Suggestion(false, null, List.of(), reason);
    }

    private synchronized boolean acquire(long user) {
        long now = clock.getAsLong();
        cooldown.values().removeIf(until -> until <= now);
        if (cooldown.size() >= 4096 || cooldown.containsKey(user)) return false;
        cooldown.put(user, Long.MAX_VALUE);
        return true;
    }

    private synchronized void release(long user) {
        cooldown.put(user, clock.getAsLong() + 30_000);
    }

    private <T> T limited(Callable<T> call, long millis, T busy, T timeout, T failure) {
        Future<T> future;
        try {
            future = workers.submit(call);
        } catch (RejectedExecutionException saturated) {
            return busy;
        }
        try {
            return future.get(millis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            return timeout;
        } catch (TimeoutException late) {
            future.cancel(true);
            return timeout;
        } catch (ExecutionException failed) {
            return failure;
        }
    }
}
