package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.BusinessWriteReviewAccess;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Application;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.WritePolicy;
import com.enterprise.ai.control.runtime.BusinessWriteExecutor.*;
import com.enterprise.ai.control.runtime.BusinessWriteStore.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import java.time.Duration;
import java.util.*;
import static com.enterprise.ai.control.runtime.BusinessWriteStore.*;

@Service
@Slf4j
@RequiredArgsConstructor
public class BusinessWriteService {
    private static final long VALIDITY = Duration.ofHours(24).toMillis();
    private static final long STALLED = Duration.ofMinutes(30).toMillis();
    private static final int EXPIRY_BATCH = 100;
    private String expiryCursor = "0";
    private final BusinessWriteStore store;
    private final BusinessWriteExecutor executor;
    private final BusinessApplicationDirectory applications;
    private final RuntimeProxyClient runtime;
    private final BusinessWriteReviewAccess reviews;

    /** Created by a trusted host adapter. Never accepted as a field in an employee request. */
    public record Entry(long user, String agentId, String version, String channel, String projectCode, String sessionId) {
        public Entry {
            if (user <= 0 || agentId == null || agentId.isBlank() || version == null || !version.matches("[1-9][0-9]{0,18}")
                    || projectCode == null || projectCode.isBlank() || sessionId == null || sessionId.isBlank()
                    || !("PROJECT_EMBED".equals(channel) || "HOSTED_APP".equals(channel))) throw denied();
        }
    }
    public record Catalog(String version, List<Option> options) {}
    public record Draft(String requestId, String agentId, String version, List<Step> steps) {}
    public record Action(long revision, String action, Integer index, String evidence) {}
    public record Detail(int index, String projectCode, String name, String sourceKind, String sourceRef, String version,
                         Map<String,Object> arguments, String status, String executionId, Receipt receipt, WritePolicy policy, String condition) {}
    public record History(long time, long actor, String action, Integer index, String attempt, String evidence, Receipt receipt) {}
    public record View(String id, long userId, String agentId, String version, String state, long revision,
                       long updated, long expiresAt, List<Detail> steps, List<History> history,
                       String nextAction, String channel) {}

    public Catalog catalog(Entry entry) {
        applications.requireWriteEntry(entry, null);
        return new Catalog(entry.version(), executor.options(entry.user(), entry.agentId(), entry.version(), entry));
    }

    public View create(Entry entry, Draft command) {
        if (command == null || !entry.agentId().equals(command.agentId()) || !entry.version().equals(command.version())) throw denied();
        applications.requireWriteEntry(entry, null);
        return create(entry.user(), command, entry);
    }

    private Plan hostPlan(Entry entry, String id) {
        var p = store.get(id);
        if (p.owner() != entry.user() || !entry.equals(p.data().entry())) throw denied();
        applications.requireWriteEntry(entry, null);
        return p;
    }

    public View get(Entry entry, String id) {
        return ownerView(hostPlan(entry, id));
    }

    public View action(Entry entry, String id, Action command) {
        return ownerAction(hostPlan(entry, id), entry.user(), command, true);
    }

    public Catalog catalog(long user, String agent) {
        if (agent == null || !agent.matches("[a-zA-Z0-9_-]{1,64}")) throw invalid();
        var app = new Application("AGENT", agent);
        if (!applications.mayUse(user, app)) throw denied();
        var result = runtime.getAgent(agent);
        if (!result.getStatusCode().is2xxSuccessful() || !(result.getBody() instanceof Map<?,?> row)
                || !agent.equals(row.get("id")) || !PersonalApplicationController.published("AGENT", row)) throw denied();
        String version = row.get("activeConfigVersionId").toString();
        applications.requireExecution(user, app, version, null, null, null, null);
        return new Catalog(version, executor.options(user, agent, version));
    }

    public View create(long user, Draft command) {
        return create(user, command, null);
    }

    private View create(long user, Draft command, Entry entry) {
        if (command == null || command.requestId() == null || !command.requestId().matches("[a-z0-9-]{16,64}")
                || command.steps() == null || command.steps().isEmpty() || command.steps().size() > 8) throw invalid();
        String digest = store.digest(user, entry == null ? command : List.of(command, entry));
        var existing = store.request(user, command.requestId());
        if (existing.isPresent()) return original(existing.get(), digest);
        var options = entry == null ? catalog(user, command.agentId()) : catalog(entry);
        if (!options.version().equals(command.version())) throw changed();
        var items = new ArrayList<Item>();
        for (Step step : command.steps()) {
            if (step == null || step.arguments() == null || !PersonalApplicationController.safeInput(step.arguments(), 0)) {
                throw invalid();
            }
            var selected = options.options().stream().filter(o -> matches(o, step)).findFirst()
                    .orElseThrow(BusinessWriteStore::denied);
            if (selected.policy() == null || selected.policy() == WritePolicy.BLOCK) throw denied();
            String proof = entry == null ? executor.preflight(user, command.agentId(), command.version(), step)
                    : executor.preflight(user, command.agentId(), command.version(), step, entry);
            if (proof == null || proof.isBlank()) throw denied();
            items.add(new Item(step, selected.name(), proof, Status.PENDING, null, null, null, selected.policy(), selected.condition()));
        }
        long now = now();
        var data = new Data(command.agentId(), command.version(), now + VALIDITY, items,
                List.of(new Event(now, user, "CREATED", null, null, null, null)), entry);
        var plan = new Plan(uuid(), user, command.requestId(), digest, State.DRAFT, 1, now, data);
        for (int attempt = 0; ; attempt++) {
            try {
                store.insert(plan);
                break;
            } catch (DuplicateKeyException duplicate) {
                var sameRequest = store.request(user, command.requestId());
                if (sameRequest.isPresent()) return original(sameRequest.get(), digest);
                if (attempt > 0) throw pendingConflict();
                // A new request need not wait for the next sweep. A concurrent claim still wins by revision.
                for (String id : store.conflicts(plan)) expire(id);
            }
        }
        return ownerView(plan);
    }

    private static ResponseStatusException pendingConflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "相同操作已有在途申请，请先核实该申请");
    }

    /** Also covers departed employees and embedded sessions which will never be reopened. */
    @Scheduled(fixedDelayString = "30000", initialDelayString = "30000")
    void expireAbandoned() {
        var ids = store.expiryBatch(expiryCursor, EXPIRY_BATCH);
        for (var id : ids) {
            try {
                expire(id);
            } catch (RuntimeException unavailable) {
                // Never release an unreadable plan, and do not let one bad row starve the rest.
                log.warn("Cannot expire business write plan {} ({})", id, unavailable.getClass().getSimpleName());
            }
        }
        expiryCursor = ids.size() == EXPIRY_BATCH ? ids.get(ids.size()-1) : "0";
    }

    private void expire(String id) {
        var plan = store.get(id);
        if (!Set.of(State.DRAFT, State.REVIEW, State.READY, State.BLOCKED).contains(plan.state())
                || now() < plan.data().expiresAt() || plan.data().steps().stream().anyMatch(BusinessWriteService::inFlight)) return;
        // A timeout or missing receipt is never evidence that a write did not happen.
        for (var item : plan.data().steps()) {
            if (item.status() == Status.FAILED && (item.receipt() == null
                    || !Set.of("NOT_DISPATCHED","VERIFIED_NOT_ACCEPTED").contains(item.receipt().code()))) return;
        }
        try {
            move(plan, State.EXPIRED, 0L, "EXPIRED", null, null, null);
        } catch (ResponseStatusException concurrent) {
            // Another transaction won the revision. The pending key decides whether a new request can proceed.
            if (concurrent.getStatusCode().value() != 409) throw concurrent;
        }
    }

    private View original(Plan p, String digest) {
        if (!digest.equals(p.digest())) throw changed();
        return ownerView(p);
    }

    private View ownerView(Plan p) {
        var entry = p.data().entry();
        if (entry == null) return view(p, null, applications.mayUse(p.owner(), new Application("AGENT", p.data().agent())));
        try {
            for (var item : p.data().steps()) applications.requireWriteEntry(entry, item.step().projectCode());
            return view(p, null, true);
        } catch (ResponseStatusException expired) {
            return view(p, null, false);
        }
    }

    private boolean matches(Option o, Step s) {
        return o.projectId() == s.projectId() && o.projectCode().equals(s.projectCode())
                && o.sourceKind().equals(s.sourceKind()) && o.sourceRef().equals(s.sourceRef()) && o.version().equals(s.version());
    }

    public List<View> list(PlatformAuthenticatedSession session, String project, int offset) {
        if (offset < 0 || offset > 100000 || offset % 20 != 0) throw invalid();
        long user = session.user().getId();
        if (project != null && (!reviews.permits(session.permissionGrants(), project)
                || !reviews.current(user, project))) throw denied();
        return store.list(user, project, offset).stream().map(p -> view(p, project, false))
                .filter(v -> !v.steps().isEmpty()).toList();
    }

    public View get(PlatformAuthenticatedSession session, String id, String project) {
        var p = store.get(id);
        long user = session.user().getId();
        if (project == null) {
            if (p.owner() != user) throw denied();
            return p.data().entry() == null ? ownerView(p) : view(p, null, false);
        }
        if (!Set.of(State.REVIEW, State.UNKNOWN, State.SENDING).contains(p.state())
                || p.owner() == user || !reviews.permits(session.permissionGrants(), project)
                || !reviews.current(user, project)) throw denied();
        var v = view(p, project, true);
        if (v.steps().isEmpty()) throw denied();
        return v;
    }

    private View view(Plan p, String scope, boolean details) {
        var rows = new ArrayList<Detail>();
        var history = new ArrayList<History>();
        var visible = new HashSet<Integer>();
        for (int i=0; i<p.data().steps().size(); i++) {
            var item = p.data().steps().get(i);
            var s = item.step();
            if (scope != null && (!scope.equals(s.projectCode())
                    || p.state() == State.REVIEW && !item.policy().approval())) continue;
            visible.add(i);
            boolean needsReview = p.state() == State.REVIEW && item.status() == Status.PENDING
                    || Set.of(State.SENDING, State.UNKNOWN).contains(p.state()) && inFlight(item);
            boolean show = details && !p.terminal() && (scope == null || needsReview);
            rows.add(new Detail(i, s.projectCode(), item.label(), s.sourceKind(), s.sourceRef(), s.version(),
                    show ? s.arguments() : null, item.status().name(), item.executionId(), details ? item.receipt() : null, item.policy(),
                    details ? item.condition() : null));
        }
        if (details) for (Event e : p.data().events()) {
            if (scope != null && (e.index() == null || !visible.contains(e.index()))) continue;
            history.add(new History(e.time(), e.actor(), e.action(), e.index(), e.attempt(), e.evidence(), e.receipt()));
        }
        return new View(p.id(), p.owner(), p.data().agent(), p.data().version(), p.state().name(), p.revision(),
                p.updated(), p.data().expiresAt(), rows, history,
                scope == null && details ? nextAction(p) : null, p.data().entry() == null ? "PERSONAL" : p.data().entry().channel());
    }

    static String nextAction(Plan p) {
        if (p.state() == State.READY) return "EXECUTE";
        if (p.state() != State.DRAFT) return null;
        if (p.data().steps().stream().anyMatch(i -> i.status() != Status.SUCCEEDED && i.policy().confirmation())) return "CONFIRM";
        return p.data().steps().stream().anyMatch(i -> i.status() != Status.SUCCEEDED && i.policy().approval()) ? "SUBMIT" : "DIRECT";
    }

    static boolean needsApproval(Plan p, Item item, long at) {
        return p.state() == State.REVIEW && item.policy().approval() && item.status() == Status.PENDING
                && at < p.data().expiresAt();
    }

    static boolean needsReconciliation(Plan p, Item item, long at) {
        return inFlight(item) && (p.state() == State.UNKNOWN
                || p.state() == State.SENDING && at - p.updated() >= STALLED);
    }

    private static boolean inFlight(Item i) {
        return i.status() == Status.UNKNOWN || i.status() == Status.SENDING;
    }

    public View action(PlatformAuthenticatedSession actor, String id, Action command) {
        var p = store.get(id);
        if (command == null || command.action() == null || command.revision() < 1) throw invalid();
        long user = actor.user().getId();
        if (user != p.owner()) return review(actor, p, command);
        if (p.data().entry() != null && !"CANCEL".equals(command.action())) throw denied();
        return ownerAction(p, user, command, p.data().entry() == null);
    }

    private View ownerAction(Plan p, long user, Action command, boolean details) {
        if (command == null || command.action() == null || command.index() != null || command.evidence() != null) throw invalid();
        if (p.revision() != command.revision() || p.terminal()) throw changed();
        if (p.state() == State.UNKNOWN || p.state() == State.SENDING) throw changed();
        var next = switch (command.action()) {
            case "CANCEL" -> move(p, State.CANCELLED, user, "CANCEL", null, null, null);
            case "CONFIRM", "SUBMIT", "DIRECT" -> submit(p, command.action());
            case "RESUBMIT" -> resubmit(p);
            case "EXECUTE" -> dispatch(p);
            default -> throw invalid();
        };
        return details ? ownerView(next) : view(next, null, false);
    }

    // Only explicit owner actions consume a draft. Preparing a plan never sends a write.
    private Plan submit(Plan p, String action) {
        if (p.state() != State.DRAFT || !action.equals(nextAction(p))) throw changed();
        try {
            requireValid(p, false);
        } catch (ConditionChanged change) {
            return stopCondition(p, change.item, p.owner());
        }
        var items = p.data().steps().stream().map(item -> item.status() == Status.SUCCEEDED || item.policy().approval()
                ? item : item.with(Status.AUTHORIZED, null, null, null)).toList();
        boolean approval = items.stream().anyMatch(i -> i.status() == Status.PENDING);
        var ready = save(p, approval ? State.REVIEW : State.READY, items, p.data().expiresAt(),
                new Event(now(), p.owner(), action, null, null, null, null));
        return approval ? ready : dispatch(ready);
    }

    private View review(PlatformAuthenticatedSession session, Plan p, Action a) {
        Integer n = a.index();
        long actor = session.user().getId();
        if (n == null || n < 0 || n >= p.data().steps().size()) throw denied();
        var target = p.data().steps().get(n);
        String code = target.step().projectCode();
        if (!reviews.permits(session.permissionGrants(), code) || !reviews.current(actor, code)) throw denied();
        if (a.revision() != p.revision() || p.terminal()) throw changed();
        Plan next;
        if (Set.of("APPROVE", "DENY").contains(a.action())) {
            if (p.state() != State.REVIEW || !target.policy().approval() || target.status() != Status.PENDING || a.evidence() != null) throw changed();
            boolean allow = "APPROVE".equals(a.action());
            if (allow) {
                if (!needsApproval(p, target, now())) throw changed();
                try {
                    verifyProof(p, target);
                } catch (ConditionChanged change) {
                    return view(stopCondition(p, target, actor), code, true);
                }
            }
            boolean more = p.data().steps().stream().anyMatch(i -> i != target && i.status() == Status.PENDING);
            next = move(p, !allow ? State.DENIED : more ? State.REVIEW : State.READY, actor, a.action(), n,
                    target.with(allow ? Status.APPROVED : Status.DENIED, actor, null, null), null);
            if (next.state() == State.READY && next.data().steps().stream()
                    .noneMatch(item -> item.status() != Status.SUCCEEDED && item.policy().resume())) next = dispatch(next);
        } else {
            // A timeout never means the external system rolled back.
            if (!needsReconciliation(p, target, now())) throw changed();
            if (!Set.of("VERIFIED_SUCCESS", "VERIFIED_NOT_ACCEPTED").contains(a.action())
                    || a.evidence() == null || !a.evidence().matches("[a-zA-Z0-9._/-]{4,96}")) throw invalid();
            boolean success = "VERIFIED_SUCCESS".equals(a.action());
            var prior = target.receipt();
            Receipt checked = new Receipt(success ? "SUCCEEDED" : "FAILED", a.action(),
                    prior == null ? null : prior.runId(), prior == null ? null : prior.traceId(), a.evidence());
            boolean last = p.data().steps().size() == n + 1;
            next = move(p, !success ? State.BLOCKED : last ? State.COMPLETED : State.READY, actor,
                    a.action(), n, target.with(success ? Status.SUCCEEDED : Status.FAILED, target.reviewer(),
                            target.executionId(), checked), a.evidence());
        }
        return view(next, code, true);
    }

    private Plan resubmit(Plan p) {
        if (p.state() != State.EXPIRED && p.state() != State.BLOCKED && p.state() != State.READY && p.state() != State.REVIEW
                && !(p.state() == State.DRAFT && now() >= p.data().expiresAt())) throw changed();
        List<Item> items = new ArrayList<>();
        for (Item item : p.data().steps()) {
            if (item.status() == Status.SUCCEEDED) items.add(item);
            else {
                verifyProof(p, item);
                items.add(item.with(Status.PENDING, null, null, null));
            }
        }
        return save(p, State.DRAFT, items, now() + VALIDITY,
                new Event(now(), p.owner(), "RESUBMIT", null, null, null, null));
    }

    private static final class ConditionChanged extends ResponseStatusException {
        final Item item;
        ConditionChanged(Item item) {
            super(HttpStatus.CONFLICT, "来源数据、员工身份或办理条件已变化，请重新核对后发起新申请");
            this.item = item;
        }
    }

    private Plan stopCondition(Plan p, Item item, long actor) {
        for (int i = 0; i < p.data().steps().size(); i++)
            if (p.data().steps().get(i) == item)
                return move(p, State.BLOCKED, actor, "CONDITION_STOPPED", i, item, null);
        throw changed();
    }

    private void verifyProof(Plan p, Item item) {
        try {
            String live = p.data().entry() == null ? executor.preflight(p.owner(), p.data().agent(), p.data().version(), item.step())
                    : executor.preflight(p.owner(), p.data().agent(), p.data().version(), item.step(), p.data().entry());
            if (!item.proof().equals(live)) throw denied();
        } catch (RuntimeException invalid) {
            if (item.condition() != null) throw new ConditionChanged(item);
            throw invalid;
        }
    }

    private void requireValid(Plan p, boolean approved) {
        if (now() >= p.data().expiresAt()) throw changed();
        for (var item : p.data().steps()) {
            if (item.status() == Status.SUCCEEDED) continue;
            if (item.policy() == WritePolicy.BLOCK) throw denied();
            if (approved && !approved(p, item, false)) throw denied();
            verifyProof(p, item);
        }
        if (now() >= p.data().expiresAt()) throw changed();
    }

    private boolean approved(Plan p, Item item, boolean sending) {
        if (item.policy() == WritePolicy.BLOCK) return false;
        if (!item.policy().approval()) return (sending || item.status() == Status.AUTHORIZED) && item.reviewer() == null;
        return (sending || item.status() == Status.APPROVED) && item.reviewer() != null && item.reviewer() != p.owner()
                && reviews.current(item.reviewer(), item.step().projectCode());
    }

    private boolean stillApproved(Plan intent, int index) {
        var current = store.get(intent.id());
        var item = current.data().steps().get(index);
        return current.state() == State.SENDING && current.revision() == intent.revision()
                && item.status() == Status.SENDING
                && Objects.equals(item.executionId(), intent.data().steps().get(index).executionId())
                && approved(current, item, true)
                && now() < current.data().expiresAt();
    }

    private Plan dispatch(Plan p) {
        if (p.state() != State.READY) throw changed();
        for (int n=0; n<p.data().steps().size(); n++) {
            var item = p.data().steps().get(n);
            if (item.status() == Status.SUCCEEDED) continue;
            try {
                requireValid(p, true);
            } catch (ConditionChanged change) {
                return stopCondition(p, change.item, p.owner());
            } catch (RuntimeException unavailable) {
                return move(p, State.BLOCKED, p.owner(), "PREFLIGHT_STOPPED", n, item, null);
            }
            String id = uuid();
            p = move(p, State.SENDING, p.owner(), "DISPATCH", n, item.with(Status.SENDING, item.reviewer(), id, null), null);
            Receipt result;
            try {
                Plan intent = p;
                int index = n;
                result = p.data().entry() == null
                        ? executor.execute(p.owner(), p.data().agent(), p.data().version(), item.step(), item.proof(), id,
                                () -> stillApproved(intent, index))
                        : executor.execute(p.owner(), p.data().agent(), p.data().version(), item.step(), item.proof(), id,
                                () -> stillApproved(intent, index), p.data().entry());
            } catch (RuntimeException uncertain) {
                result = null;
            }
            if (result == null) result = new Receipt("UNKNOWN", "NO_RECEIPT", null, null, null);
            boolean ok = "SUCCEEDED".equals(result.status());
            boolean failed = "FAILED".equals(result.status());
            boolean last = n == p.data().steps().size()-1;
            var stepState = ok ? Status.SUCCEEDED : failed ? Status.FAILED : Status.UNKNOWN;
            var next = ok ? (last ? State.COMPLETED : State.READY) : failed ? State.BLOCKED : State.UNKNOWN;
            p = move(p, next, p.owner(), stepState.name(), n, item.with(stepState, item.reviewer(), id, result), null);
            if (!ok) break;
        }
        return p;
    }

    private Plan move(Plan p, State next, long actor, String action, Integer n, Item item, String evidence) {
        var items = new ArrayList<>(p.data().steps());
        if (n != null) items.set(n, item);
        return save(p, next, items, p.data().expiresAt(), new Event(now(), actor, action, n,
                item == null ? null : item.executionId(), evidence, item == null ? null : item.receipt()));
    }

    private Plan save(Plan p, State next, List<Item> items, long deadline, Event event) {
        var events = new ArrayList<>(p.data().events());
        events.add(event);
        Data data = new Data(p.data().agent(), p.data().version(), deadline, items, events, p.data().entry());
        var updated = new Plan(p.id(), p.owner(), p.requestId(), p.digest(), next, p.revision()+1, event.time(), data);
        if (p.state() == State.EXPIRED && next == State.DRAFT) {
            try {
                return store.reopen(updated);
            } catch (DuplicateKeyException pending) {
                throw pendingConflict();
            }
        }
        return store.update(updated);
    }

    long now() { return System.currentTimeMillis(); }
    private static String uuid() { return UUID.randomUUID().toString().replace("-", ""); }
    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "请核对步骤、参数和回执编号");
    }
}
