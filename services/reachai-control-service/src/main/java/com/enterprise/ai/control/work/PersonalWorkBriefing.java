package com.enterprise.ai.control.work;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.work.PersonalReportPreferences.Settings;
import com.enterprise.ai.control.work.PersonalWorkBriefModelService.Suggestion;
import com.enterprise.ai.control.work.PersonalWorkService.Item;
import com.enterprise.ai.control.work.PersonalWorkService.Snapshot;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.DayOfWeek;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

/** The authorized work snapshot is the only source for both the briefing and in-app notifications. */
@Service
@RequiredArgsConstructor
@Slf4j
public class PersonalWorkBriefing {
    private final PersonalWorkService work;
    private final PersonalReportPreferences preferences;
    private final PersonalWorkBriefModelService models;

    public record Notice(String id, String key, long time, boolean urgent) {}
    public record Signals(int count, int dailyCount, String day, boolean watchExceptions, List<Notice> latest) {}
    public record Overview(@JsonUnwrapped PersonalWorkService.Summary work, Signals signals) {}
    public record Options(Settings settings, List<String> availableProjects, List<String> unavailable) {}
    public record Range(String period, String from, String through, String zone, long since, long until) {
        static Range of(String period, ZonedDateTime now) {
            var today = now.toLocalDate();
            var day = switch (Objects.toString(period, "")) {
                case "today" -> today;
                case "yesterday" -> today.minusDays(1);
                case "week" -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择今天、昨天或本周");
            };
            var last = "yesterday".equals(period) ? day : today;
            return new Range(period, day.toString(), last.toString(), now.getZone().getId(),
                    day.atStartOfDay(now.getZone()).toInstant().toEpochMilli(),
                    "yesterday".equals(period) ? today.atStartOfDay(now.getZone()).toInstant().toEpochMilli()
                            : now.toInstant().toEpochMilli() + 1);
        }

        boolean includes(Item item) {
            long time = item.work().updatedAt();
            return since <= time && time < until;
        }
    }
    public record Digest(Range range, boolean focused, int projectCount, int changed, int finished,
                         int exceptions, Map<String,Integer> counts, Map<String,List<Item>> preview,
                         List<Item> attention, List<String> unavailable) {}
    public record Generate(String period, boolean focused, String modelInstanceId) {}
    public record Result(Digest digest, Suggestion suggestion) {}

    public Overview overview(PlatformAuthenticatedSession actor) {
        Snapshot view = work.current(actor);
        Signals signals = null;
        try {
            signals = signals(view, preferences.get(actor.user().getId()), ZonedDateTime.now());
        } catch (RuntimeException e) {
            // A settings outage must neither hide actionable items nor turn muted alerts back on.
            log.warn("Personal notification settings unavailable ({})", e.getClass().getSimpleName());
        }
        return new Overview(PersonalWorkService.summary(view), signals);
    }

    static Signals signals(Snapshot view, Settings settings, ZonedDateTime now) {
        var yesterday = Range.of("yesterday", now);
        boolean daily = "daily".equals(settings.mode()) && !settings.quiet();
        int due = 0;
        // Reserve space for each stream so a backlog of unread exceptions cannot mask fresh milestones.
        int eligible = 0;
        var alerts = new ArrayList<Notice>();
        var ordinary = new ArrayList<Notice>();
        for (var item : view.items()) {
            var w = item.work();
            if (!w.report() || item.read() || !settings.includes(w.projectCode())) continue;
            boolean urgent = settings.immediateExceptions() && w.exceptional();
            if (!urgent) {
                if (settings.quiet()) continue;
                if (daily) {
                    if (yesterday.includes(item)) due++;
                    continue;
                }
                if ("completed".equals(settings.mode()) && !"done".equals(w.state())) continue;
            }
            eligible++;
            var target = urgent ? alerts : ordinary;
            if (target.size() < 12) {
                target.add(new Notice(item.id(), PersonalWorkService.revisionOf(item), w.updatedAt(), urgent));
            }
        }
        int priority = Math.min(alerts.size(), 12 - Math.min(6, ordinary.size()));
        var latest = new ArrayList<>(alerts.subList(0, priority));
        latest.addAll(ordinary.subList(0, Math.min(ordinary.size(), 12 - priority)));
        return new Signals(eligible, due, yesterday.from(), settings.immediateExceptions(), List.copyOf(latest));
    }

    public Options options(PlatformAuthenticatedSession actor) {
        var view = work.current(actor);
        return new Options(preferences.get(actor.user().getId()), PersonalWorkService.projects(view), view.unavailable());
    }

    public Digest brief(PlatformAuthenticatedSession actor, String period, boolean focused) {
        var range = Range.of(period, ZonedDateTime.now());
        var settings = focused ? preferences.get(actor.user().getId()) : null;
        return digest(work.current(actor), range, settings);
    }

    static Digest digest(Snapshot view, Range range, Settings focus) {
        var items = view.items().stream().filter(i -> focus == null || focus.includes(i.work().projectCode())).toList();
        var changed = items.stream().filter(range::includes).toList();
        var attention = changed.stream().filter(i -> i.work().exceptional()).toList();
        var finished = changed.stream().filter(i -> "done".equals(i.work().state())).toList();
        var summary = PersonalWorkService.summary(new Snapshot(items, view.unavailable()));
        var preview = new LinkedHashMap<>(summary.preview());
        preview.put("done", finished.stream().limit(5).toList());
        preview.put("report", items.stream().filter(i -> i.work().report() && !i.read()).limit(5).toList());
        preview.put("changed", changed.stream().limit(5).toList());
        return new Digest(range, focus != null && !focus.projects().isEmpty(), focus == null ? 0 : focus.projects().size(),
                changed.size(), finished.size(), attention.size(), summary.counts(), preview,
                attention.stream().limit(5).toList(), view.unavailable());
    }

    public Result generate(PlatformAuthenticatedSession actor, Generate request) {
        if (request == null || request.modelInstanceId() == null || request.modelInstanceId().isBlank()
                || request.modelInstanceId().length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择可用模型");
        }
        var before = brief(actor, request.period(), request.focused());
        if (!before.unavailable().isEmpty()) return fallback(before, "部分来源暂不可用，当前只展示已核对的工作。");
        var counts = before.counts();
        if (counts.get("todo") + counts.get("unread") + counts.get("follow") + before.finished() == 0) {
            return fallback(before, "当前没有需要整理的工作。");
        }
        var suggestion = models.suggest(actor, request.modelInstanceId(), counts.get("todo"), counts.get("unread"),
                counts.get("follow"), before.finished());
        // Re-check the current scope after inference. Never serve the snapshot from before a long call.
        var after = brief(actor, request.period(), request.focused());
        if (!after.unavailable().isEmpty() || !counts.equals(after.counts()) || before.finished() != after.finished()
                || !before.range().from().equals(after.range().from())) {
            return fallback(after, "工作信息已更新，已展示最新数据，请重新整理。");
        }
        return new Result(after, suggestion);
    }

    private Result fallback(Digest digest, String reason) {
        return new Result(digest, new Suggestion(false, null, List.of(), reason));
    }
}
