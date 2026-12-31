package com.enterprise.ai.control.memory;

import com.enterprise.ai.control.memory.PersonalMemoryService.QueryCommand;
import com.enterprise.ai.control.memory.PersonalMemoryService.QueryHit;
import com.enterprise.ai.control.memory.PersonalMemorySharedQueryService.SharedHit;
import com.enterprise.ai.control.memory.PersonalMemorySharedQueryService.SharedResult;

import java.util.*;
import java.util.regex.Pattern;

import static com.enterprise.ai.control.memory.PersonalMemoryService.normalize;
import static com.enterprise.ai.control.memory.PersonalMemoryService.semanticSourceRef;

/** One lexical plan per request, independent of the caller, business vocabulary and execution engine. */
final class PersonalMemoryLocalRecall {
    private static final Set<String> RESIDENT = Set.of(semanticSourceRef("response-language"),
            semanticSourceRef("response-detail"));
    private static final Pattern WORD = Pattern.compile("[a-z0-9]+(?:[._-][a-z0-9]+)*|\\p{IsHan}+");
    // A lexical view of the note editor's syntax, not an HTML renderer. Each body stops
    // at its own delimiter or line break; no recursive groups or unbounded backtracking.
    private static final Pattern NOTE_TOKEN = Pattern.compile(
            "(?m)(?=^|[*_!`\\[|])(?:"                            // skip ordinary text
            + "^ {0,3}(`{3,}+|~{3,}+)[^\\r\\n]*+"              // 1: fenced code
            + "|^ {0,3}(?:#{1,6}|>|[-+*]|[0-9]{1,9}[.)])[ \\t]++"
            + "|^ {0,3}\\|[- \\t:|]++$|(?<!\\S)\\|(?=\\s|$)"    // table rule or cell boundary
            + "|`([^`\\r\\n]++)`"                               // remaining groups keep visible text
            + "|!?\\[([^\\[\\]\\r\\n]++)\\]\\([^()\\r\\n]++\\)"
            + "|\\*\\*([^*\\r\\n]++)\\*\\*"
            + "|(?<!\\*)\\*(?=\\S)([^*\\r\\n]++)(?<!\\s)\\*(?!\\*)"
            + "|(?<!\\w)__([^_\\r\\n]++)__(?!\\w)"
            + "|(?<!\\w)_(?=\\S)([^_\\r\\n]++)(?<!\\s)_(?!\\w))");
    // Remove conversational scaffolding, never add synonyms or infer a project.
    private static final Pattern FILLER = Pattern.compile(
            "(?:最[早晚先后]|第)[〇零一二三四五六七八九十百千两]+|"
            + "请问|请帮我|帮我|麻烦|查一下|查询|查找|搜索|之前|以前|关于|一下|现在|记得|记住|记录的|保存的|"
            + "知道|能否|能不能|告诉我|有关|相关|什么|如何|怎么|哪个|哪些|多少|时候|是否|需要|可以|应该|"
            + "有没有|有无|如果|这个|那个|还有|以及|给我|我们|我的|请|的|了|吗|呢|呀|啊|是|和|在");
    // A lone two-character overlap in two longer sentences is weak evidence. Prefer an
    // independent subject, including one introduced by a pronoun, classifier or preposition.
    private static final Pattern SUBJECT_PREFIX = Pattern.compile(
            "(?:[给把将对跟从向让与为]|[这那哪每某一两][个项件把种位张份条段款次类本套组只])$");
    private static final Set<String> STOP = Set.of("what","how","does","did","where","when","who","is","are",
            "was","were","the","my","me","do","can","could","you","please","find","search","show","tell",
            "about","from","for","with","in","at","on","of","to","and","or","an","it","this","that","your");
    private static final Comparator<SharedHit> RANK = Comparator
            .comparingDouble((SharedHit s) -> s.hit().score()).reversed()
            .thenComparing(s -> s.linkId() != null)
            .thenComparing(s -> s.hit().updatedAt(), Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(s -> s.hit().id());
    private final String query;
    private final boolean automatic;
    private final Set<String> literals = new LinkedHashSet<>();
    private final Set<String> identifiers = new LinkedHashSet<>();
    private final Set<String> phrases = new LinkedHashSet<>();
    private final Set<String> fragments = new LinkedHashSet<>();
    private final Set<String> bigrams = new LinkedHashSet<>();
    private final Set<String> subjectPairs = new LinkedHashSet<>();
    private final Set<String> profileKeys;
    final int topK;
    final int maxChars;

    PersonalMemoryLocalRecall(QueryCommand command) {
        topK = Math.max(1, Math.min(command.topK() == null ? 8 : command.topK(), 50));
        maxChars = Math.max(256, Math.min(command.maxChars() == null ? 6000 : command.maxChars(), 32000));
        automatic = command.automatic();
        query = normalize(command.query());
        profileKeys = PersonalMemoryService.profileIntents(query);
        var words = WORD.matcher(query);
        int lastClause = Math.max(query.lastIndexOf('，'), query.lastIndexOf(','));
        while (words.find() && literals.size() + phrases.size() < 48) {
            String word = words.group();
            if (Character.UnicodeScript.of(word.codePointAt(0)) != Character.UnicodeScript.HAN) {
                if (word.length() < 2 || STOP.contains(word)) continue;
                literals.add(word);
                if (word.length() >= 3 && word.chars().anyMatch(Character::isDigit)) identifiers.add(word);
                continue;
            }
            for (String part : FILLER.split(word, 48)) {
                if (part.codePointCount(0,part.length()) < 2) continue;
                // A short trailing qualifier by itself is not the subject of a longer request.
                // Keep its trigrams, and allow a strong title/tag or another co-occurring pair.
                boolean qualifier = !phrases.isEmpty() && part.length() <= 3
                        && phrases.iterator().next().length() > 2 && word.contains("的" + part);
                if (!qualifier) phrases.add(part);
                // Weak, overlapping windows are a fallback when no complete term was found.
                for (int i = 0; i < part.length() && bigrams.size() < 64;) {
                    int next = part.offsetByCodePoints(i, 1);
                    if (next == part.length()) break;
                    int end = part.offsetByCodePoints(next, 1);
                    String pair = part.substring(i, end);
                    bigrams.add(pair);
                    boolean introduced = SUBJECT_PREFIX.matcher(part).region(Math.max(0, i - 2), i).find();
                    if (introduced || !qualifier && (i == 0 || i == 2 && part.length() > 5
                            && words.start() > lastClause)) {
                        subjectPairs.add(pair);
                    }
                    if (end < part.length()) fragments.add(part.substring(i, part.offsetByCodePoints(end, 1)));
                    i = next;
                }
            }
        }
    }

    private static boolean wordChar(char ch) {
        return ch >= 'a' && ch <= 'z' || ch >= '0' && ch <= '9';
    }

    /**
     * Peer SQL prefilters the original text. A term split by markup may be found locally only;
     * do not expand a linked read to every formatted note just to cover this case.
     */
    Set<String> peerTerms() {
        if (!identifiers.isEmpty()) return identifiers.size() <= 10 ? identifiers : Set.of();
        var terms = new LinkedHashSet<>(literals);
        terms.addAll(bigrams);
        return terms.size() <= 10 ? terms : Set.of();
    }

    /** A separator joins an identifier only when surrounded by alphanumeric characters. */
    private static boolean continues(String text, int position, int direction) {
        if (position < 0 || position >= text.length()) return false;
        if (wordChar(text.charAt(position))) return true;
        int adjacent = position + direction;
        return "._-".indexOf(text.charAt(position)) >= 0 && adjacent >= 0 && adjacent < text.length()
                && wordChar(text.charAt(adjacent));
    }

    private static int index(String text, String word) {
        for (int start = text.indexOf(word); start >= 0; start = text.indexOf(word,start+1)) {
            if (!continues(text,start-1,-1) && !continues(text,start+word.length(),1)) return start;
        }
        return -1;
    }

    private record Match(int score, int offset, boolean identifier) {}
    private static final Match NONE = new Match(0,0,false);

    private Match match(String text, boolean label) {
        if (text.isBlank() || query.isBlank()) return NONE;
        boolean exact = text.equals(query);
        int score = exact ? 32 : 0, offset = 0, best = 0;
        boolean identifier = false;
        for (String word : literals) {
            int at = index(text,word);
            if (at < 0) continue;
            boolean id = identifiers.contains(word);
            identifier |= id;
            int weight = id ? 40 : 6;
            score += weight;
            if (weight > best) { best = weight; offset = at; }
        }
        for (String phrase : phrases) {
            int at = text.indexOf(phrase);
            if (at < 0) continue;
            int weight = Math.min(18, 3 + phrase.length());
            score += weight;
            if (weight > best) { best = weight; offset = at; }
        }
        if (!exact && label && text.length() >= 2 && text.codePoints().allMatch(
                c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN)
                && phrases.stream().anyMatch(s -> s.contains(text))) score += 9;
        if (best == 0) {
            for (String phrase : fragments) {
                int at = text.indexOf(phrase);
                if (at < 0) continue;
                if (best == 0) offset = at;
                score += 2;
                if (++best == 6) break;
            }
        }
        if (score == 0) {
            boolean subject = false;
            for (String pair : bigrams) {
                int at = text.indexOf(pair);
                if (at < 0) continue;
                if (score == 0) offset = at;
                subject |= subjectPairs.contains(pair);
                if (++score == 3) break;
            }
            if (score == 1 && !subject) return NONE;
        }
        return score == 0 ? NONE : new Match(score,offset,identifier);
    }

    private static boolean note(String type) {
        return "NOTE".equals(type) || "FACT".equals(type);
    }

    /** Only long manual results need a map from a plain-text match back into the original Markdown. */
    private static String readable(String source, int[] offsets) {
        if (source == null || source.isEmpty()) return source;
        var token = NOTE_TOKEN.matcher(source);
        if (!token.find()) return source;
        var out = new StringBuilder(source.length());
        String fence = null;
        int from = 0;
        do {
            if (fence != null) {
                if (token.start(1) < 0 || !token.group(1).startsWith(fence)
                        || !source.substring(token.end(1),token.end()).isBlank()) continue;
                fence = null;
            } else {
                fence = token.group(1);
            }
            append(out, source, from, token.start(), offsets);
            for (int group = 2; group <= token.groupCount(); group++) {
                if (token.start(group) >= 0) {
                    append(out, source, token.start(group), token.end(group), offsets);
                    break;
                }
            }
            from = token.end();
            if (token.start(1) >= 0) {
                if (from < source.length() && source.charAt(from) == '\r') from++;
                if (from < source.length() && source.charAt(from) == '\n') from++;
            }
        } while (token.find());
        append(out, source, from, source.length(), offsets);
        return out.toString();
    }

    private static void append(StringBuilder out, String source, int start, int end, int[] offsets) {
        if (offsets != null) {
            int next = out.length();
            for (int i = start; i < end; i++) offsets[next++] = i;
        }
        out.append(source, start, end);
    }

    double score(PersonalMemoryEntity memory, List<String> tags, boolean projected) {
        String key = memory.getSemanticKey();
        boolean resident = automatic && key != null && RESIDENT.contains(key)
                && ("PREFERENCE".equals(memory.getMemoryType()) || "RULE".equals(memory.getMemoryType()));
        double project = memory.getProjectCode() == null ? 0.0 : 0.5;
        if (query.isEmpty()) return !automatic ? 5 + project : resident ? 1 + project : 0;
        Match title = match(normalize(memory.getTitle()),true);
        String body = memory.getContent();
        Match content = match(normalize(note(memory.getMemoryType()) ? readable(body,null) : body),false);
        int tagScore = 0;
        boolean id = title.identifier || content.identifier;
        for (String tag : tags) {
            Match m = match(normalize(tag),true);
            tagScore = Math.max(tagScore,m.score);
            id |= m.identifier;
        }
        // A matching generic noun cannot rescue the wrong item number.
        if (!identifiers.isEmpty() && !id) return resident ? 1 + project : 0;
        double relevance = title.score * 1.6 + content.score + tagScore * 1.4;
        if (key != null && profileKeys.contains(key)) relevance += 12;
        if (relevance > 0 || projected) return 5 + relevance + project + (projected ? 4 : 0);
        return resident ? 1 + project : 0;
    }

    /** Resolve semantic conflicts on complete values, then deduplicate, reserve slots and cut snippets exactly once. */
    SharedResult select(List<SharedHit> candidates, boolean truncated, boolean unavailable) {
        var slots = new HashMap<String,SharedHit>();
        var conflicts = new HashSet<String>();
        for (SharedHit row : candidates) {
            String key = row.hit().semanticKey();
            if (key == null) continue;
            var first = slots.putIfAbsent(key,row);
            if (first == null) continue;
            if (row.linkId() == null) {
                slots.put(key,row);
                conflicts.remove(key);
            } else if (first.linkId() != null && !normalize(first.hit().content()).equals(normalize(row.hit().content()))) {
                conflicts.add(key);
            }
        }
        var ranked = candidates.stream().filter(c -> {
            String key = c.hit().semanticKey();
            return c.hit().score() > 0 && (key == null || !conflicts.contains(key) && slots.get(key) == c);
        }).sorted(RANK).toList();
        var ids = new HashSet<Long>();
        var texts = new HashSet<String>();
        var primary = new ArrayList<SharedHit>();
        var resident = new ArrayList<SharedHit>();
        for (var row : ranked) {
            if (!ids.add(row.hit().id()) || !texts.add(normalize(row.hit().content()))) continue;
            if (automatic && row.hit().score() < 2) resident.add(row);
            else primary.add(row);
        }
        int capacity = Math.min(topK, Math.max(1, maxChars / 48));
        int reserve = Math.min(resident.size(), Math.min(2, Math.max(1, capacity / 3)));
        if (!primary.isEmpty()) reserve = Math.min(reserve, capacity - 1);
        int count = Math.min(primary.size(), capacity - reserve);
        var chosen = new ArrayList<>(primary.subList(0,count));
        chosen.addAll(resident.subList(0,reserve));
        truncated |= chosen.size() < primary.size() + resident.size();
        var selected = new ArrayList<SharedHit>();
        int used = 0;
        for (int i=0; i<chosen.size(); i++) {
            SharedHit row = chosen.get(i);
            QueryHit hit = row.hit();
            // Reserve text for later matches and stable preferences. Include titles and ellipses in the budget.
            int left = chosen.size() - i;
            int limit = Math.min(i < count ? 1200 : 256, maxChars - used - (left-1) * Math.min(96,maxChars/chosen.size()));
            if (limit < 8) { truncated = true; break; }
            String title = hit.title();
            if (title != null && title.length() > limit/3) {
                title = clip(title, match(title.toLowerCase(Locale.ROOT), true).offset, limit / 3);
                truncated = true;
            }
            int available = limit - (title == null ? 0 : title.length());
            String body = hit.content();
            int[] offsets = !automatic && note(hit.type()) && body.length() > available ? new int[body.length()] : null;
            String plain = note(hit.type()) && (automatic || offsets != null) ? readable(body,offsets) : body;
            if (automatic) body = plain;
            if (body.length() > available) {
                int at = match((automatic ? body : plain).toLowerCase(Locale.ROOT),false).offset;
                if (offsets != null && plain.length() < body.length() && at < plain.length()) at = offsets[at];
                body = clip(body,at,available);
                truncated = true;
            }
            used += (title == null ? 0 : title.length()) + body.length();
            var snippet = new QueryHit(hit.id(),hit.type(),title,body,hit.score(),hit.updatedAt(),hit.projectCode(),
                    hit.revision(),hit.semanticKey());
            selected.add(new SharedHit(row.owner(),row.linkId(),snippet));
        }
        return new SharedResult(List.copyOf(selected),used,truncated,unavailable);
    }

    private static String clip(String text, int anchor, int size) {
        if (text.length() <= size) return text;
        if (size < 3) return "…";
        int start = Math.max(0,Math.min(text.length() - size + 1,anchor - size/3));
        // Move forward to a code point boundary. Moving backward could cut off a match at the very end.
        if (start > 0 && Character.isLowSurrogate(text.charAt(start))) start++;
        int end = Math.min(text.length(),start+size-(start > 0 ? 1 : 0));
        if (end < text.length()) end--;
        if (end > start && Character.isHighSurrogate(text.charAt(end-1))) end--;
        return (start == 0 ? "" : "…") + text.substring(start,end) + (end == text.length() ? "" : "…");
    }
}
