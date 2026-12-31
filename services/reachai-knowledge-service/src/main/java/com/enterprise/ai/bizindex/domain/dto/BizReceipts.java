package com.enterprise.ai.bizindex.domain.dto;

import java.util.List;

public final class BizReceipts {
    private BizReceipts() {}

    public record Item(String bizId, Long revision, String status, String message) {}

    public record Write(int received, int accepted, int unchanged, int failed, List<Item> items) {
        public static Write of(List<Item> items) {
            int accepted = 0, unchanged = 0;
            for (var item : items) {
                if ("ACCEPTED".equals(item.status())) accepted++;
                if ("UNCHANGED".equals(item.status())) unchanged++;
            }
            return new Write(items.size(), accepted, unchanged, items.size() - accepted - unchanged, items);
        }
    }

    public record Status(List<Item> items) {}
    public record Retry(int accepted) {}
    public record Declaration(String indexCode, String status) {}
    public record Candidate(String bizId, float score, String sourceVersion) {}
    public record Candidates(List<Candidate> results, long costMs) {
        public static Candidates from(BizSearchResponse response) {
            return new Candidates(response.getResults().stream()
                    .map(row -> new Candidate(row.getBizId(), row.getScore(), row.getSourceVersion()))
                    .toList(), response.getCostMs());
        }
    }
}
