package com.enterprise.ai.control.mcp.application.employee;

import java.util.*;
import java.util.regex.Pattern;

/** BM25 over the visible snapshot. Retain frequencies, but only for query terms. */
final class BusinessBm25 {
    private static final Pattern TOKEN = Pattern.compile("\\p{IsHan}+|[\\p{L}\\p{N}&&[^\\p{IsHan}]]+");
    private BusinessBm25() {}

    static double[] scores(String query, List<String> documents) {
        var terms = new HashSet<String>();
        tokenize(query, terms::add);
        var df = new HashMap<String, Integer>();
        var counts = new ArrayList<Map<String, Integer>>();
        int n = documents.size();
        int[] lengths = new int[n];
        double total = 0;
        for (int i = 0; i < n; i++) {
            var tf = new HashMap<String, Integer>();
            lengths[i] = tokenize(documents.get(i), token -> {
                if (terms.contains(token)) tf.merge(token, 1, Integer::sum);
            });
            total += lengths[i];
            tf.keySet().forEach(term -> df.merge(term, 1, Integer::sum));
            counts.add(tf);
        }
        double[] scores = new double[n];
        if (total == 0) return scores;
        for (int i = 0; i < n; i++) {
            double normalization = 1.2 * (0.25 + 0.75 * lengths[i] * n / total);
            for (var entry : counts.get(i).entrySet()) {
                int frequency = entry.getValue();
                int docs = df.get(entry.getKey());
                double idf = Math.log1p((n - docs + 0.5) / (docs + 0.5));
                scores[i] += idf * frequency * 2.2 / (frequency + normalization);
            }
        }
        return scores;
    }

    private static int tokenize(String input, java.util.function.Consumer<String> accept) {
        var matcher = TOKEN.matcher(Objects.toString(input, "").toLowerCase(Locale.ROOT));
        int length = 0;
        while (matcher.find()) {
            String word = matcher.group();
            if (Character.UnicodeScript.of(word.codePointAt(0)) != Character.UnicodeScript.HAN) {
                accept.accept(word);
                length++;
                continue;
            }
            int[] chars = word.codePoints().toArray();
            for (int j = 0; j < chars.length; j++) {
                accept.accept(new String(chars, j, 1));
                length++;
                if (j > 0) {
                    accept.accept(new String(chars, j - 1, 2));
                    length++;
                }
            }
        }
        return length;
    }
}
