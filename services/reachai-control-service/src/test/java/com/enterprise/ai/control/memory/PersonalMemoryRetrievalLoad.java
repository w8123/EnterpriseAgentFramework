package com.enterprise.ai.control.memory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import static com.enterprise.ai.control.memory.PersonalMemoryRetrievalFixture.*;

/** Optional isolated measurement, no listeners, remote calls, files with original user content or caches. */
public final class PersonalMemoryRetrievalLoad {
    private static final int WARMUPS = 5;
    private static final int REQUESTS = 200;
    private static final String[] SUBJECTS = {"门禁卡", "会议录音", "流程表", "值班室", "景观灯",
            "借用单", "安静区", "寄送地址", "体验课", "标签机"};

    private PersonalMemoryRetrievalLoad() {}

    public static void main(String[] args) throws Exception {
        var path = Path.of(args[0]);
        Files.createDirectories(path);
        for (int count : new int[]{10, 100, 1_000}) {
            for (int peers : new int[]{0, 5, 32}) {
                var file = path.resolve("scale-" + count + "-" + peers + ".json");
                var result = cell(count, peers, REQUESTS);
                JSON.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), result);
                System.out.println(JSON.writeValueAsString(result));
            }
        }
    }

    static Map<String,Object> cell(int count, int peers, int requests) throws Exception {
        try (var env = new PersonalMemoryRetrievalFixture(peers)) {
            for (int peer = 0; peer <= peers; peer++) {
                for (int seq = 0; seq < count; seq++) {
                    String number = number(peer, seq);
                    env.add(id(peer, seq), identity(peer), null, "NOTE", "登记 " + number,
                            SUBJECTS[seq % SUBJECTS.length] + "的借用记录编号 " + number + "，存放在第"
                                    + (seq + 1) + "号资料箱。", null, null);
                }
            }
            env.flush();
            long[] times = new long[requests];
            int degraded = 0, missed = 0, missedOwn = 0, slow = 0, chars = 0;
            long[] before = null;
            for (int i = 0; i < WARMUPS + requests; i++) {
                if (i == WARMUPS) before = env.counts();
                int target = i % 2 == 0 ? 0 : peers;
                int seq = (i * 37) % count;
                var cmd = command("请找一下 " + number(target, seq) + " 那份材料");
                long start = System.nanoTime();
                var result = env.shared.query(OWNER, cmd);
                long elapsed = System.nanoTime() - start;
                if (i < WARMUPS) continue;
                times[i - WARMUPS] = elapsed;
                if (elapsed > 750_000_000L) slow++;
                if (result.sharingUnavailable()) degraded++;
                if (result.hits().stream().noneMatch(hit -> Objects.equals(id(target, seq), hit.hit().id()))) {
                    missed++;
                    if (target == 0) missedOwn++;
                }
                if (result.usedChars() > CHARS || result.hits().size() > K) throw new AssertionError("budget breach");
                chars += result.usedChars();
            }
            Arrays.sort(times);
            var after = env.counts();
            var row = new LinkedHashMap<String,Object>();
            row.put("perOwner", count);
            row.put("peers", peers);
            row.put("requests", requests);
            row.put("warmups", WARMUPS);
            row.put("p50ms", times[(requests - 1) / 2] / 1e6);
            row.put("p95ms", times[(int)Math.ceil(requests * .95) - 1] / 1e6);
            row.put("maxMs", times[requests - 1] / 1e6);
            row.put("over750ms", slow);
            row.put("degraded", degraded);
            row.put("targetMisses", missed);
            row.put("ownerMisses", missedOwn);
            row.put("avgChars", (double)chars / requests);
            row.put("selectsPerQuery", (after[0] - before[0]) / (double)requests);
            row.put("rowsPerQuery", (after[1] - before[1]) / (double)requests);
            row.put("memoryRowsPerQuery", (after[2] - before[2]) / (double)requests);
            if (after[0] <= before[0] || after[2] <= before[2]) throw new AssertionError("no SQL metered");
            return row;
        }
    }

    private static long id(int peer, int seq) { return 10_000L + peer * 1_000L + seq; }
    private static String number(int peer, int seq) { return "B" + id(peer, seq); }
}
