package com.enterprise.ai.control.memory;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemoryService.EraseAllCommand;
import com.enterprise.ai.control.memory.PersonalMemoryService.QueryCommand;
import com.enterprise.ai.control.memory.PersonalMemoryService.RememberCommand;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings("unchecked")
class PersonalMemoryServiceTest {

    @BeforeAll
    static void initializeMyBatisMetadata() {
        Configuration configuration = new Configuration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, "pm"), PersonalMemoryEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, "pm-group"),
                PersonalMemoryGroupEntity.class);
    }

    @Test
    void listingBindsTheOwnerAndBoundsTheOffsetAndPageSize() {
        Fixture f = fixture();
        f.service.list(principal("user-a"), "personal", null, null, null, 501, 37);
        f.service.list(principal("user-b"), "personal", null, null, null, 0, -1);
        var queries = ArgumentCaptor.forClass(Wrapper.class);
        verify(f.memoryMapper, times(2)).selectList(queries.capture());
        var first = (LambdaQueryWrapper<?>) queries.getAllValues().get(0);
        var second = (LambdaQueryWrapper<?>) queries.getValue();
        assertTrue(first.getSqlSegment().endsWith("LIMIT 200 OFFSET 37"));
        assertTrue(second.getSqlSegment().endsWith("LIMIT 1 OFFSET 0"));
        assertTrue(first.getParamNameValuePairs().containsValue("user-a"));
        assertTrue(second.getParamNameValuePairs().containsValue("user-b"));
    }

    @Test
    void rememberStoresOneOwnedRowWithItsSourceAgentAndPublishesIt() {
        Fixture fixture = fixture();
        PersonalMemoryService.RememberResult result = fixture.service.remember(principal("user-1"),
                new RememberCommand("PREFERENCE", "response-language", "回复语言", "请默认使用中文回答",
                        List.of("language"), null, "request-1", PersonalMemoryService.SOURCE_CONVERSATION,
                        "session-1", "trace-1", "agent-1", null, null, null));

        assertTrue(result.created());
        assertEquals(List.of("language"), result.memory().tags());
        ArgumentCaptor<PersonalMemoryEntity> row = ArgumentCaptor.forClass(PersonalMemoryEntity.class);
        verify(fixture.memoryMapper).insert(row.capture());
        assertEquals("default", row.getValue().getTenantId());
        assertEquals("user-1", row.getValue().getOwnerId());
        assertEquals("agent-1", row.getValue().getSourceAgentId());
        assertEquals("CONVERSATION", row.getValue().getSourceType());
        assertEquals(PersonalMemoryService.semanticSourceRef("response-language"), row.getValue().getSemanticKey());
        assertEquals(PersonalMemoryService.contentHash("请默认使用中文回答"), row.getValue().getContentSha256());
        assertEquals("personal", row.getValue().getScopeKey());
        assertEquals(PREFERENCE_GROUP, row.getValue().getGroupId());
        verify(fixture.outbox).enqueueUpsert(any(), eq(row.getValue()));
    }

    @Test
    void identicalContentReturnsTheExistingMemory() {
        Fixture fixture = fixture();
        PersonalMemoryEntity existing = memory(9L, "user-1", "PREFERENCE", "请始终简洁回答");
        when(fixture.memoryMapper.selectOne(any(Wrapper.class))).thenReturn(existing);

        PersonalMemoryService.RememberResult result = fixture.service.remember(principal("user-1"),
                new RememberCommand("PREFERENCE", null, null, "请始终  简洁回答", null, null, null,
                        null, null, null, null, null, null, null));

        assertTrue(result.idempotentReplay());
        assertEquals(9L, result.memory().id());
        verify(fixture.memoryMapper, never()).insert(any(PersonalMemoryEntity.class));
    }

    @Test
    void oldProfileKeyCannotClaimSingletonStatus() {
        Fixture fixture = fixture();
        assertEquals(400, assertThrows(ResponseStatusException.class, () ->
                fixture.service.remember(principal("user-1"), new RememberCommand("FACT", "profile:location",
                        null, "我住在上海", null, null, null, "CONVERSATION", null, null, null, null, null, null)))
                .getStatusCode().value());
        verify(fixture.memoryMapper, never()).insert(any(PersonalMemoryEntity.class));
    }

    @Test
    void samePreferenceKeyRequiresConfirmationOfTheEarlierValue() {
        Fixture fixture = fixture();
        PersonalMemoryEntity language = memory(9L, "user-1", "PREFERENCE", "用中文回答");
        language.setSemanticKey(PersonalMemoryService.semanticSourceRef("response-language"));
        when(fixture.memoryMapper.selectOne(any(Wrapper.class))).thenReturn(language);
        PersonalMemoryService.RememberResult result = fixture.service.remember(principal("user-1"),
                new RememberCommand("PREFERENCE", "response-language", "语言", "用英文回答", null, null, null,
                        "CONVERSATION", null, null, "agent-2", null, null, null));
        assertTrue(result.requiresConfirmation());
        assertFalse(result.created());
        assertFalse(result.idempotentReplay());
        assertEquals("用中文回答", language.getContent());
        verify(fixture.memoryMapper, never()).updateById(language);
        verify(fixture.memoryMapper, never()).insert(any(PersonalMemoryEntity.class));
    }

    @Test
    void missingWriteGuardCannotSilentlyDisableLockingAndReceipts() {
        var mapper = mock(PersonalMemoryMapper.class);
        var groupService = groups();
        assertThrows(NullPointerException.class,
                () -> new PersonalMemoryService(mapper, groupService, new ObjectMapper(), null, null, null, null, 1_000));
    }

    @Test
    void newMemoryReturns429WhenTheOwnerQuotaIsFull() {
        PersonalMemoryMapper memoryMapper = mock(PersonalMemoryMapper.class);
        PersonalMemoryService service = new PersonalMemoryService(memoryMapper, groups(),
                new ObjectMapper(), mock(PersonalMemoryWriteGuard.class), null, null, null, 2);
        when(memoryMapper.selectCount(any(Wrapper.class))).thenReturn(2L);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.remember(principal("user-1"), new RememberCommand("NOTE", null, null, "新的记忆",
                        null, null, null, null, null, null, null, null, null, null)));

        assertEquals(429, error.getStatusCode().value());
        verify(memoryMapper, never()).insert(any(PersonalMemoryEntity.class));
    }

    @Test
    void rejectsCredentialLikeContentAndNullCommandsBeforeWriting() {
        Fixture fixture = fixture();

        assertEquals(400, assertThrows(ResponseStatusException.class,
                () -> fixture.service.remember(principal("user-1"), new RememberCommand("NOTE", null, null,
                        "api_key=sk-abcdefghijklmnopqrstuvwxyz123456", null, null, null, null, null, null, null, null, null, null)))
                .getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class,
                () -> fixture.service.remember(principal("user-1"), null)).getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class,
                () -> fixture.service.update(principal("user-1"), 9L, null)).getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class,
                () -> fixture.service.query(principal("user-1"), null)).getStatusCode().value());
        verify(fixture.memoryMapper, never()).insert(any(PersonalMemoryEntity.class));
    }

    @Test
    void anotherUsersMemoryIsNotFound() {
        Fixture fixture = fixture();
        when(fixture.memoryMapper.selectById(9L)).thenReturn(memory(9L, "victim", "FACT", "private fact"));
        when(fixture.memoryMapper.selectByIdForUpdate(9L)).thenReturn(memory(9L, "victim", "FACT", "private fact"));

        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> fixture.service.get(principal("attacker"), 9L)).getStatusCode().value());
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> fixture.service.forget(principal("attacker"), 9L, "rev-9")).getStatusCode().value());
        verify(fixture.memoryMapper, never()).deleteById(any(Long.class));
    }

    @Test
    void sameUserIdInAnotherBusinessDomainCannotReadOrDeleteMemory() {
        Fixture fixture = fixture();
        var secret = memory(9L, "user-1", "FACT", "private fact");
        secret.setOwnerDomain("BUSINESS:erp-a");
        when(fixture.memoryMapper.selectById(9L)).thenReturn(secret);
        when(fixture.memoryMapper.selectByIdForUpdate(9L)).thenReturn(secret);
        var other = PersonalMemoryPrincipal.business("default", "user-1", "ERP-B");
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> fixture.service.get(other, 9L)).getStatusCode().value());
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> fixture.service.forget(other, 9L, "rev-9")).getStatusCode().value());
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> fixture.service.get(principal("user-1"), 9L)).getStatusCode().value());
        verify(fixture.memoryMapper, never()).deleteById(any(Long.class));
    }

    @Test
    void forgetDeletesTheRowAndItsProjection() {
        Fixture fixture = fixture();
        when(fixture.memoryMapper.selectByIdForUpdate(9L)).thenReturn(memory(9L, "user-1", "FACT", "我的身份证信息"));

        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> fixture.service.forget(principal("user-1"), 9L, null)).getStatusCode().value());
        fixture.service.forget(principal("user-1"), 9L, "rev-9");

        verify(fixture.memoryMapper).deleteById(9L);
        verify(fixture.outbox).enqueueDelete(any(), eq(9L), isNull());
    }

    @Test
    void eraseAllNeedsTheConfirmationAndCorrelatesEveryDelete() {
        Fixture fixture = fixture();
        assertEquals(400, assertThrows(ResponseStatusException.class,
                () -> fixture.service.eraseAll(principal("user-1"), new EraseAllCommand("yes", null)))
                .getStatusCode().value());
        verify(fixture.memoryMapper, never()).selectOwnedForUpdate(any(), any(), any());

        when(fixture.memoryMapper.selectOwnedForUpdate("default", "user-1", "PLATFORM")).thenReturn(List.of(
                memory(1L, "user-1", "FACT", "a"), memory(2L, "user-1", "NOTE", "b")));
        when(fixture.groupService.deleteAll(principal("user-1"))).thenReturn(4);

        PersonalMemoryService.EraseAllView result = fixture.service.eraseAll(principal("user-1"),
                new EraseAllCommand(PersonalMemoryService.ERASE_ALL_CONFIRMATION, null), "request-42");

        assertEquals(2, result.memoriesErased());
        assertEquals(4, result.groupsErased());
        verify(fixture.memoryMapper).deleteById(1L);
        verify(fixture.memoryMapper).deleteById(2L);
        verify(fixture.outbox).enqueueDelete(any(), eq(1L), eq("request-42"));
        verify(fixture.outbox).enqueueDelete(any(), eq(2L), eq("request-42"));
        verify(fixture.groupService).deleteAll(principal("user-1"));
    }

    @Test
    void queryRanksRelevantMemoriesWithinTheCharacterBudget() {
        Fixture fixture = fixture();
        PersonalMemoryEntity language = memory(1L, "user-1", "PREFERENCE", "默认使用中文回答");
        language.setTitle("回复语言");
        PersonalMemoryEntity city = memory(2L, "user-1", "FACT", "我住在青岛");
        when(fixture.memoryMapper.selectList(any(Wrapper.class))).thenReturn(List.of(city, language));

        PersonalMemoryService.QueryResult result = fixture.service.query(principal("user-1"),
                new QueryCommand("中文回答", null, 5, 256, "session-1", "trace-1", "agent-1", null));

        assertEquals(List.of(1L), result.hits().stream().map(PersonalMemoryService.QueryHit::id).toList());
        assertTrue(result.usedChars() <= result.maxChars());
    }

    @Test
    void queryFindsChineseNoteInNaturalSentenceWithoutRecallingUnrelatedNote() {
        Fixture fixture = fixture();
        PersonalMemoryEntity relevant = memory(1L, "user-1", "NOTE", "我的秘密代号是蓝色星球");
        PersonalMemoryEntity unrelated = memory(2L, "user-1", "NOTE", "我的纪念日是六月一日");
        when(fixture.memoryMapper.selectList(any(Wrapper.class))).thenReturn(List.of(relevant, unrelated));

        PersonalMemoryService.QueryResult result = fixture.service.query(principal("user-1"),
                new QueryCommand("我保存的秘密代号是什么？请直接回答。", null, 5, 512, null, null, null, null));

        assertEquals(List.of(1L), result.hits().stream().map(PersonalMemoryService.QueryHit::id).toList());
    }

    @Test
    void queryKeepsPreferencesAndMatchesFactsByContent() {
        Fixture fixture = fixture();
        PersonalMemoryEntity language = memory(1L, "user-1", "PREFERENCE", "请默认使用中文回答");
        language.setSemanticKey(PersonalMemoryService.semanticSourceRef("response-language"));
        PersonalMemoryEntity city = memory(2L, "user-1", "FACT", "我住在青岛");
        PersonalMemoryEntity unrelated = memory(3L, "user-1", "NOTE", "我的纪念日是六月一日");
        when(fixture.memoryMapper.selectList(any(Wrapper.class))).thenReturn(List.of(unrelated, language, city));

        var search = new QueryCommand("我住在青岛", null, 5, 512, null, null, null, null);
        PersonalMemoryService.QueryResult result = fixture.service.query(principal("user-1"), search.forTurn());

        assertEquals(List.of(2L, 1L), result.hits().stream().map(PersonalMemoryService.QueryHit::id).toList());
        assertEquals(List.of(2L), fixture.service.query(principal("user-1"), search).hits().stream()
                .map(PersonalMemoryService.QueryHit::id).toList());
    }

    @Test
    void exactIdentifierRejectsPrefixesAndSameNounWithDifferentNumbers() {
        Fixture fixture = fixture();
        var actual = memory(1L, "user-1", "NOTE", "归档 AX-102 后复核");
        when(fixture.memoryMapper.selectList(any(Wrapper.class))).thenReturn(List.of(actual,
                memory(2L, "user-1", "NOTE", "归档 AX-1024"),
                memory(3L, "user-1", "NOTE", "归档 AX-102-B"),
                memory(4L, "user-1", "NOTE", "归档 TAX-102")));
        var query = new QueryCommand("请帮我查一下ax-102归档", null, 8, 256, null, null, null, null);
        assertEquals(List.of(1L), fixture.service.query(principal("user-1"), query).hits()
                .stream().map(PersonalMemoryService.QueryHit::id).toList());
    }

    @Test
    void twoCharacterTermsAreSearchableButQuestionWordsAreNot() {
        Fixture fixture = fixture();
        var note = memory(1L, "user-1", "NOTE", "周末完成归档");
        when(fixture.memoryMapper.selectList(any(Wrapper.class))).thenReturn(List.of(note,
                memory(2L, "user-1", "RULE", "请问如何保留此前的版本"),
                memory(3L, "user-1", "NOTE", "归还文件")));
        var query = new QueryCommand("请问如何归档", null, 8, 256, null, null, null, null);
        assertEquals(List.of(1L), fixture.service.query(principal("user-1"), query).hits()
                .stream().map(PersonalMemoryService.QueryHit::id).toList());
        assertTrue(fixture.service.query(principal("user-1"), new QueryCommand(
                "请问如何", null, 8, 256, null, null, null, null).forTurn()).hits().isEmpty());
    }

    @Test
    void isolatedHanBigramNeedsAWordBoundaryButAQualifiedSubjectStillMatches() {
        Fixture fixture = fixture();
        when(fixture.memoryMapper.selectList(any(Wrapper.class))).thenReturn(List.of(
                memory(1L, "user-1", "NOTE", "花瓶摆在窗边"),
                memory(2L, "user-1", "NOTE", "文具随身携带"),
                memory(3L, "user-1", "NOTE", "第一天安排下午讨论")));
        var query = new QueryCommand("那种花瓶有多高", null, 8, 256, null, null, null, null);
        assertEquals(List.of(1L), fixture.service.query(principal("user-1"), query).hits()
                .stream().map(PersonalMemoryService.QueryHit::id).toList());
        var incidental = new QueryCommand("第一批采购文具预算", null, 8, 256, null, null, null, null);
        assertTrue(fixture.service.query(principal("user-1"), incidental).hits().isEmpty());
    }

    @Test
    void snippetsKeepMatchAndResidentWithinOneBudgetIncludingTitlesAndEllipses() {
        Fixture fixture = fixture();
        var note = memory(1L, "user-1", "NOTE", "🙂".repeat(800) + " AX-102 " + "🙂".repeat(100));
        note.setTitle("标题".repeat(60));
        var resident = memory(2L, "user-1", "PREFERENCE", "默认使用中文回答");
        resident.setSemanticKey(PersonalMemoryService.semanticSourceRef("response-language"));
        var all = new java.util.ArrayList<>(List.of(note, resident));
        for (long id = 3; id <= 55; id++) all.add(memory(id, "user-1", "NOTE", "AX-102 的另一段 " + id));
        when(fixture.memoryMapper.selectList(any(Wrapper.class))).thenReturn(all);
        var query = new QueryCommand("AX-102", null, 50, 256, null, null, null, null).forTurn();
        note.setUpdatedAt(LocalDateTime.now().plusMinutes(1));
        var result = fixture.service.query(principal("user-1"), query);
        var first = result.hits().get(0);
        assertEquals(1L, first.id());
        assertTrue(first.content().contains("AX-102"));
        assertTrue(first.content().startsWith("…"));
        assertTrue(first.content().codePoints().noneMatch(c -> c >= 0xd800 && c <= 0xdfff));
        assertTrue(result.hits().stream().anyMatch(h -> h.id() == 2L));
        assertTrue(result.truncated());
        assertTrue(result.usedChars() <= 256);
        assertEquals(result.usedChars(), result.hits().stream()
                .mapToInt(h -> (h.title() == null ? 0 : h.title().length()) + h.content().length()).sum());
    }

    @Test
    void cutoffNeverDropsTheEndOfTheMatchAtASurrogateBoundary() {
        Fixture fixture = fixture();
        var note = memory(1L, "user-1", "NOTE", "🙂说明".repeat(400) + "最后一次确认完成");
        when(fixture.memoryMapper.selectList(any(Wrapper.class))).thenReturn(List.of(note));
        var query = new QueryCommand("确认完成", null, 6, 6000, null, null, null, null);
        var result = fixture.service.query(principal("user-1"), query);
        assertTrue(result.truncated());
        assertTrue(result.hits().get(0).content().endsWith("最后一次确认完成"));
        assertTrue(result.usedChars() <= 1200);
    }

    @Test
    void projectSettingsOverridePersonalValuesBeforeScoringAndNeverCrossProject() {
        Fixture fixture = fixture();
        var personal = memory(1L, "user-1", "PREFERENCE", "默认使用中文回答");
        var project = memory(2L, "user-1", "PREFERENCE", "默认使用英文回答");
        project.setProjectCode("alpha");
        project.setScopeKey("project:alpha");
        var foreign = memory(3L, "user-1", "NOTE", "默认使用中文回答");
        foreign.setProjectCode("beta");
        foreign.setScopeKey("project:beta");
        String key = PersonalMemoryService.semanticSourceRef("response-language");
        personal.setSemanticKey(key);
        project.setSemanticKey(key);
        when(fixture.memoryMapper.selectList(any(Wrapper.class))).thenReturn(List.of(personal, project, foreign));
        var query = new QueryCommand("请问默认语言", null, 8, 256, null, null, null, "alpha");
        assertEquals(List.of(2L), fixture.service.query(principal("user-1"), query).hits()
                .stream().map(PersonalMemoryService.QueryHit::id).toList());
        assertEquals(List.of(2L), fixture.service.queryProjectOnly(principal("user-1"), query).hits()
                .stream().map(PersonalMemoryService.QueryHit::id).toList());
    }

    @Test
    void dualTrackRecallPreventsManyStickyPreferencesFromCrowdingOutQueryMatchedNotesAndTags() {
        Fixture fixture = fixture();
        List<PersonalMemoryEntity> manySticky = new java.util.ArrayList<>();
        for (long i = 1; i <= 10; i++) {
            PersonalMemoryEntity rule = memory(i, "user-1", i <= 5 ? "RULE" : "PREFERENCE",
                    i == 1 ? "默认使用中文回答" : "通用输出格式偏好 #" + i);
            if (i == 1) rule.setSemanticKey(PersonalMemoryService.semanticSourceRef("response-language"));
            manySticky.add(rule);
        }
        PersonalMemoryEntity matchedNote = memory(91L, "user-1", "NOTE", "华东仓周盘点需排除待检锁库批次");
        matchedNote.setTagsJson("[\"sku102\",\"盘点口径\"]");
        List<PersonalMemoryEntity> all = new java.util.ArrayList<>(manySticky);
        all.add(matchedNote);
        when(fixture.memoryMapper.selectList(any(Wrapper.class))).thenReturn(all);

        PersonalMemoryService.QueryResult result = fixture.service.query(principal("user-1"),
                new QueryCommand("查一下SKU102库存盘点需要注意什么", null, 8, 6000, null, null, null, null).forTurn());

        List<Long> ids = result.hits().stream().map(PersonalMemoryService.QueryHit::id).toList();
        assertEquals(List.of(91L, 1L), ids);
    }

    @Test
    void knowledgeProjectionCannotSuppressPreferencesAndShadowModeCannotRerank() {
        PersonalMemoryMapper memoryMapper = mock(PersonalMemoryMapper.class);
        PersonalMemoryKnowledgeQueryClient queryClient = mock(PersonalMemoryKnowledgeQueryClient.class);
        PersonalMemoryRetrievalTelemetry telemetry = mock(PersonalMemoryRetrievalTelemetry.class);
        PersonalMemoryService service = new PersonalMemoryService(memoryMapper, groups(),
                new ObjectMapper(), mock(PersonalMemoryWriteGuard.class), null, queryClient, telemetry, 1000);
        when(queryClient.queryScoped(any(), any(), any(), eq(15)))
                .thenReturn(new PersonalMemoryKnowledgeQueryClient.QueryAttempt(
                        PersonalMemoryKnowledgeQueryMode.ACTIVE, true, true, List.of(99L), 1L, "SUCCESS"));
        var preference = memory(1L, "user-1", "PREFERENCE", "请始终简洁回答");
        preference.setSemanticKey(PersonalMemoryService.semanticSourceRef("response-detail"));
        when(memoryMapper.selectList(any(Wrapper.class))).thenReturn(
                List.of(memory(99L, "user-1", "NOTE", "发布说明需要列出验证证据"), preference));

        PersonalMemoryService.QueryResult active = service.query(principal("user-1"),
                new QueryCommand("帮我准备发布说明", null, 5, 512, null, null, null, null).forTurn());
        assertEquals(List.of(99L, 1L), active.hits().stream().map(PersonalMemoryService.QueryHit::id).toList());

        PersonalMemoryKnowledgeQueryClient.QueryAttempt shadow = new PersonalMemoryKnowledgeQueryClient.QueryAttempt(
                PersonalMemoryKnowledgeQueryMode.SHADOW, true, true, List.of(2L), 10L, "SUCCESS");
        when(queryClient.queryScoped(any(), any(), any(), eq(15))).thenReturn(shadow);
        when(memoryMapper.selectList(any(Wrapper.class))).thenReturn(
                List.of(memory(1L, "user-1", "NOTE", "发布说明要包含验证证据"),
                        memory(2L, "user-1", "NOTE", "完全无关的纪念日")),
                List.of());

        PersonalMemoryService.QueryResult result = service.query(principal("user-1"),
                new QueryCommand("发布说明", null, 5, 512, null, null, null, null));
        assertEquals(List.of(1L), result.hits().stream().map(PersonalMemoryService.QueryHit::id).toList());
        verify(queryClient).record(telemetry, shadow, List.of(1L), Set.of(1L, 2L), 5);
    }

    @Test
    void projectMemoryLandsInThatProjectLayerAndShowsItsGroup() {
        Fixture fixture = fixture();

        PersonalMemoryService.RememberResult result = fixture.service.remember(principal("user-1"),
                new RememberCommand(null, null, null, "查库存默认看 1 号仓", null, null, null,
                        PersonalMemoryService.SOURCE_AI_TOOL, null, null, null, "yudao-erp", null, null));

        ArgumentCaptor<PersonalMemoryEntity> row = ArgumentCaptor.forClass(PersonalMemoryEntity.class);
        verify(fixture.memoryMapper).insert(row.capture());
        assertEquals("project:yudao-erp", row.getValue().getScopeKey());
        assertEquals("yudao-erp", row.getValue().getProjectCode());
        assertEquals(PROJECT_NOTE_GROUP, row.getValue().getGroupId());
        assertEquals("NOTE", row.getValue().getMemoryType());
        assertEquals("PROJECT", result.memory().layer());
        assertEquals("芋道 ERP", result.memory().layerName());
        assertEquals("笔记", result.memory().groupName());
    }

    @Test
    void filingAMemoryNeverChangesItsUsage() {
        Fixture fixture = fixture();
        PersonalMemoryEntity note = memory(9L, "user-1", "NOTE", "报表用表格展示");
        note.setGroupId(NOTE_GROUP);
        when(fixture.memoryMapper.selectByIdForUpdate(9L)).thenReturn(note);

        PersonalMemoryService.MemoryView moved = fixture.service.update(principal("user-1"), 9L,
                new PersonalMemoryService.UpdateCommand(null, null, null, null, null, PREFERENCE_GROUP, note.getRevisionKey()));

        assertEquals(PREFERENCE_GROUP, note.getGroupId());
        assertEquals("NOTE", note.getMemoryType());
        assertEquals("偏好", moved.groupName());
        verify(fixture.memoryMapper).updateById(note);
    }

    @Test
    void lifecycleDeletesExpiredMemories() {
        Fixture fixture = fixture();
        PersonalMemoryEntity expired = memory(9L, "user-1", "NOTE", "expired private content");
        expired.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        PersonalMemoryEntity extended = memory(10L, "user-1", "NOTE", "extended");
        extended.setExpiresAt(LocalDateTime.now().plusDays(1));
        when(fixture.memoryMapper.selectList(any(Wrapper.class))).thenReturn(List.of(expired, extended));
        when(fixture.memoryMapper.selectByIdForUpdate(9L)).thenReturn(expired);
        when(fixture.memoryMapper.selectByIdForUpdate(10L)).thenReturn(extended);

        assertEquals(1, fixture.service.expireDue(50));

        verify(fixture.memoryMapper, times(1)).deleteById(any(Long.class));
        verify(fixture.memoryMapper).deleteById(9L);
        verify(fixture.outbox).enqueueDelete(any(), eq(9L), isNull());
    }

    private static final Long PREFERENCE_GROUP = 11L;
    private static final Long NOTE_GROUP = 12L;
    private static final Long PROJECT_NOTE_GROUP = 21L;

    private static Fixture fixture() {
        PersonalMemoryMapper memoryMapper = mock(PersonalMemoryMapper.class);
        PersonalMemoryGroupService groupService = groups();
        PersonalMemoryIndexOutboxService outbox = mock(PersonalMemoryIndexOutboxService.class);
        PersonalMemoryService service = new PersonalMemoryService(memoryMapper, groupService,
                new ObjectMapper(), mock(PersonalMemoryWriteGuard.class), outbox, null, null, 1000);
        // The service reads back every mutation instead of returning the pre-flush entity.
        java.util.Map<Long, PersonalMemoryEntity> rows = new java.util.HashMap<>();
        when(memoryMapper.insert(any(PersonalMemoryEntity.class))).thenAnswer(call -> {
            PersonalMemoryEntity entity = call.getArgument(0);
            entity.setId(9L);
            rows.put(9L, entity);
            return 1;
        });
        when(memoryMapper.updateById(any(PersonalMemoryEntity.class))).thenAnswer(call -> {
            PersonalMemoryEntity entity = call.getArgument(0);
            rows.put(entity.getId(), entity);
            return 1;
        });
        when(memoryMapper.selectByIdForUpdate(anyLong())).thenAnswer(call -> rows.get(call.<Long>getArgument(0)));
        when(memoryMapper.deleteById(anyLong())).thenReturn(1);
        return new Fixture(service, memoryMapper, groupService, outbox);
    }

    /** Personal layer 「偏好」/「笔记」 and one project layer 「笔记」, resolved the way the real service does. */
    private static PersonalMemoryGroupService groups() {
        PersonalMemoryGroupService groupService = mock(PersonalMemoryGroupService.class);
        PersonalMemoryGroupEntity preference = group(PREFERENCE_GROUP, null, "偏好", "PREFERENCE");
        PersonalMemoryGroupEntity note = group(NOTE_GROUP, null, "笔记", "NOTE");
        PersonalMemoryGroupEntity projectNote = group(PROJECT_NOTE_GROUP, "yudao-erp", "笔记", "NOTE");
        when(groupService.target(any(), any(), any(), any())).thenAnswer(invocation -> {
            Long groupId = invocation.getArgument(2);
            if (groupId != null) {
                return List.of(preference, note, projectNote).stream()
                        .filter(group -> group.getId().equals(groupId)).findFirst().orElseThrow();
            }
            PersonalMemoryScope scope = invocation.getArgument(1);
            if (!scope.personal()) return projectNote;
            return "PREFERENCE".equals(PersonalMemoryGroupService.kindFor(invocation.getArgument(3)))
                    ? preference : note;
        });
        when(groupService.groupsById(any())).thenReturn(Map.of(PREFERENCE_GROUP, preference, NOTE_GROUP, note,
                PROJECT_NOTE_GROUP, projectNote));
        return groupService;
    }

    private static PersonalMemoryGroupEntity group(Long id, String projectCode, String name, String kind) {
        PersonalMemoryGroupEntity group = new PersonalMemoryGroupEntity();
        group.setId(id);
        group.setTenantId("default");
        group.setOwnerId("user-1");
        group.setOwnerDomain("PLATFORM");
        group.setScopeKey(PersonalMemoryScope.of(projectCode).key());
        group.setProjectCode(projectCode);
        group.setProjectName(projectCode == null ? null : "芋道 ERP");
        group.setName(name);
        group.setKind(kind);
        return group;
    }

    static PersonalMemoryPrincipal principal(String userId) {
        return new PersonalMemoryPrincipal("default", userId, 1L, "platform-user", "platform-session");
    }

    static PersonalMemoryEntity memory(Long id, String userId, String type, String content) {
        PersonalMemoryEntity memory = new PersonalMemoryEntity();
        memory.setId(id);
        memory.setRevisionKey("rev-" + id);
        memory.setGroupId("PREFERENCE".equals(PersonalMemoryGroupService.kindFor(type)) ? PREFERENCE_GROUP : NOTE_GROUP);
        memory.setMemoryKey("pm-" + id);
        memory.setTenantId("default");
        memory.setOwnerId(userId);
        memory.setOwnerDomain("PLATFORM");
        memory.setScopeKey("personal");
        memory.setMemoryType(type);
        memory.setContent(content);
        memory.setContentSha256(PersonalMemoryService.contentHash(content));
        memory.setSourceType("MANUAL");
        memory.setCreatedAt(LocalDateTime.now());
        memory.setUpdatedAt(LocalDateTime.now());
        return memory;
    }

    private record Fixture(PersonalMemoryService service,
                           PersonalMemoryMapper memoryMapper,
                           PersonalMemoryGroupService groupService,
                           PersonalMemoryIndexOutboxService outbox) {
    }
}
