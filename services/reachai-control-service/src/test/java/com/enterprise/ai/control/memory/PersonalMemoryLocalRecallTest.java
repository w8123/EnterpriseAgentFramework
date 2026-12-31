package com.enterprise.ai.control.memory;

import com.enterprise.ai.control.memory.PersonalMemoryService.QueryCommand;
import com.enterprise.ai.control.memory.PersonalMemoryService.QueryHit;
import com.enterprise.ai.control.memory.PersonalMemorySharedQueryService.SharedHit;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PersonalMemoryLocalRecallTest {
    @Test void ranksVisibleNoteTextAndReturnsMarkdownOnlyForManualReads() {
        String source = "## 仓**库**\n- [交接说明](https://example.test/internal-A99)\n> 次日交接";
        for (String type : List.of("NOTE", "FACT")) {
            assertEquals("仓库\n交接说明\n次日交接", read("仓库", type, source, true));
            assertEquals(source, read("仓库", type, source, false));
            assertEquals(0, score(plan("internal-A99",true),type,source));
        }
        for (String type : List.of("RULE", "PREFERENCE")) {
            assertEquals(source, read("交接", type, source, true));
        }
    }

    @Test void keepsIdentifierBoundariesAndDoesNotWidenThePeerPrefilter() {
        String source = "| 单号 | 资料 |\n| --- | --- |\n| **SO_01-482.3** | `order_item_id` |";
        var plan = plan("SO_01-482.3", true);
        assertEquals(Set.of("so_01-482.3"), plan.peerTerms());
        String plain = read("SO_01-482.3", "NOTE", source, true);
        assertTrue(plain.contains("SO_01-482.3"));
        assertTrue(plain.contains("order_item_id"));
        assertFalse(plain.contains("|"));
        assertEquals(0, score(plan("SO_01-482",true),"NOTE",source));
        assertEquals(0, score(plan("item",true),"NOTE",source));
    }

    @Test void preservesCodeBodiesEvenWhenTheyContainMarkdownDelimiters() {
        String code = "# comment\ncat order_42_id | grep '**注意**'\nvalue = x * y * z";
        String source = "## 示例\n````sh\n" + code + "\n```\n````\n- **结束**";
        String plain = read("order_42_id", "NOTE", source, true);
        assertTrue(plain.contains(code + "\n```"));
        assertFalse(plain.contains("````sh"));
        assertTrue(plain.endsWith("结束"));
    }

    @Test void clipsAtTheMatchInBothTheOriginalAndReadableCoordinateSystems() {
        String source = "[目录](https://example.test/manual)\n".repeat(250) + "通**道**\n" + "📎".repeat(600);
        assertTrue(read("通道", "NOTE", source, true).contains("通道"));
        assertTrue(read("通道", "NOTE", source, false).contains("通**道**"));
    }

    @Test void toleratesLongUnclosedDelimitersAndDoesNotAlterPlainNotes() {
        String source = "[".repeat(5000) + "*".repeat(5000) + "\n" + "_".repeat(5000) + "\n货架编号";
        assertTrue(read("货架编号", "NOTE", source, true).contains("货架编号"));
        String plain = "货架编号 order_42_id\n数量 = a * b * c";
        assertEquals(plain, read("货架编号", "NOTE", plain, true));
    }

    private static PersonalMemoryLocalRecall plan(String query, boolean automatic) {
        return new PersonalMemoryLocalRecall(new QueryCommand(query,null,4,256,null,null,null,null,automatic));
    }

    private static double score(PersonalMemoryLocalRecall plan, String type, String content) {
        var memory = new PersonalMemoryEntity();
        memory.setMemoryType(type);
        memory.setContent(content);
        double score = plan.score(memory,List.of(),false);
        assertEquals(content,memory.getContent());
        return score;
    }

    private static String read(String query, String type, String content, boolean automatic) {
        var plan = plan(query,automatic);
        double score = score(plan,type,content);
        assertTrue(score > 0, "No match: " + query);
        var hit = new QueryHit(1L,type,null,content,score,null,null,"revision", null);
        var result = plan.select(List.of(new SharedHit(null,null,hit)),false,false);
        var snippet = result.hits().get(0).hit();
        assertEquals("revision",snippet.revision());
        assertEquals(content,hit.content());
        assertEquals(snippet.content().length(),result.usedChars());
        assertTrue(result.usedChars() <= 256);
        return snippet.content();
    }
}
