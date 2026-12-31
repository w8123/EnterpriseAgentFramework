package com.enterprise.ai.control.work;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Set;
import java.util.function.Predicate;

/** Additional filters on the same actor-scoped snapshot used by the work tabs. */
final class PersonalWorkSearch {
    private static final Set<String> APPROVALS = Set.of("platform", "workflow", "mcp", "review");

    private PersonalWorkSearch() {}

    static Filter compile(String searchMode, Long updatedFrom, Long updatedUntil, Long delegatedFrom, Long delegatedUntil) {
        boolean byDelegation = delegatedFrom != null || delegatedUntil != null;
        if (byDelegation && (updatedFrom != null || updatedUntil != null)) throw invalid();
        Long from = byDelegation ? delegatedFrom : updatedFrom;
        Long until = byDelegation ? delegatedUntil : updatedUntil;
        if (invalidTime(from) || invalidTime(until) || from != null && until != null && from >= until) throw invalid();
        Predicate<PersonalWorkService.Item> predicate = switch (searchMode == null ? "" : searchMode.strip()) {
            case "" -> item -> true;
            case "open" -> item -> !"done".equals(item.work().state());
            case "approvals" -> item -> APPROVALS.contains(item.work().kind());
            case "unreadReports" -> item -> item.work().report() && !item.read();
            // A report may also be closed. Match once, without treating closure as success.
            case "results" -> item -> item.work().report() || "done".equals(item.work().state());
            default -> throw invalid();
        };
        return new Filter(predicate, from, until, byDelegation);
    }

    record Filter(Predicate<PersonalWorkService.Item> predicate, Long from, Long until, boolean byDelegation) {
        boolean matches(PersonalWorkService.Item item) {
            if (byDelegation && (!"delegation".equals(item.work().kind()) || item.work().delegatedAt() == null)) return false;
            long time = byDelegation ? item.work().delegatedAt() : item.work().updatedAt();
            if ((from != null || until != null) && time <= 0) return false;
            return (from == null || time >= from) && (until == null || time < until) && predicate.test(item);
        }
    }

    private static boolean invalidTime(Long value) {
        return value != null && (value < 0 || value > 253402300799999L);
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "请核对工作筛选条件");
    }
}
