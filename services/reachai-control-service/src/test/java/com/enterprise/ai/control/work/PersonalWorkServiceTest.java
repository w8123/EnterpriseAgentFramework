package com.enterprise.ai.control.work;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static com.enterprise.ai.control.work.PersonalWorkService.*;

class PersonalWorkServiceTest {
    private final PlatformAuthenticatedSession actor = actor(1L);
    private final List<PersonalWorkItem> items = new ArrayList<>();
    private final PersonalWorkSource ok = new PersonalWorkSource() {
        public String name(){return "source";}
        public List<PersonalWorkItem> load(PlatformAuthenticatedSession a) {return items;}
    };
    private final JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1","sa",""));
    private final PersonalWorkJournal journal = new PersonalWorkJournal(db);
    private final PersonalWorkService work = new PersonalWorkService(List.of(ok), journal);

    PersonalWorkServiceTest() {
        db.execute("""
                CREATE TABLE control_personal_work_event(owner_id BIGINT NOT NULL, work_key CHAR(64) NOT NULL,
                revision_key CHAR(64) NOT NULL, status_label VARCHAR(128) NOT NULL, event_ms BIGINT NOT NULL,
                read_ms BIGINT NULL, PRIMARY KEY(owner_id,revision_key), KEY idx_personal_work_event(owner_id,work_key,event_ms))
                """);
    }
    private static PlatformAuthenticatedSession actor(long id) {
        return new PlatformAuthenticatedSession(new PlatformPrincipal(id,"name","display"),"session", LocalDateTime.now(),List.of(),List.of(),List.of());
    }
    private static PersonalWorkItem item(String ref, int v) {
        return new PersonalWorkItem("test",ref,"erp","标题","private","todo","进度"+v,true,"v"+v,100+v,"thread",null);
    }

    @Test void duplicateReportsDoNotCompleteTasksAndHaveIndependentReceipts() throws Exception {
        items.addAll(List.of(item("1",1),item("1",1)));
        var view = PersonalWorkService.summary(work.current(actor));
        assertEquals(1,view.counts().get("todo"));
        assertEquals(1,view.byKind().get("test"));
        var row = view.preview().get("report").get(0);
        assertEquals("标题",new ObjectMapper().valueToTree(row).get("title").asText());
        var read = new ReadRequest(List.of(new Receipt(row.id(),"v1")), null);
        work.read(actor,read);
        work.read(actor,read);
        assertEquals(0,PersonalWorkService.summary(work.current(actor)).counts().get("unread"));
        assertEquals(1,PersonalWorkService.summary(work.current(actor)).counts().get("todo"));
        assertEquals(1,PersonalWorkService.summary(work.current(actor(2))).counts().get("unread"));
        assertThrows(ResponseStatusException.class,() -> work.detail(actor(2),row.id()));
        items.add(item("1",2));
        assertEquals(1,PersonalWorkService.summary(work.current(actor)).counts().get("unread"));
        assertEquals(409,assertThrows(ResponseStatusException.class,() -> work.read(actor,read)).getStatusCode().value());
        assertEquals(2,work.detail(actor,row.id()).events().size());
        items.clear();
        assertThrows(ResponseStatusException.class,() -> work.detail(actor,row.id()));
    }

    @Test void bulkReadIsBoundToTheVisibleSetAndSpansPages() {
        for (int i=0; i<305; i++) items.add(item("w"+i,1));
        var reports = new Query("report",null,null,null,null,null,null,null,10, null, null, null, null, null);
        var page = work.list(actor,reports);
        assertEquals(10,page.items().size());
        assertEquals(List.of("erp"),page.projectCodes());
        assertNotNull(page.unreadVersion());
        items.add(item("w1",2));
        var stale = new ReadRequest(null,page.unreadVersion());
        assertEquals(409,assertThrows(ResponseStatusException.class,() -> work.read(actor,stale)).getStatusCode().value());
        assertEquals(305,PersonalWorkService.summary(work.current(actor)).counts().get("unread"));
        work.read(actor,new ReadRequest(null,work.list(actor,reports).unreadVersion()));
        assertEquals(0,PersonalWorkService.summary(work.current(actor)).counts().get("unread"));
        assertEquals(305,PersonalWorkService.summary(work.current(actor)).counts().get("todo"));
    }

    @Test void tiesArePageableAndOneOutageDoesNotEraseOtherSources() {
        var unavailable = mock(PersonalWorkSource.class);
        when(unavailable.name()).thenReturn("other");
        when(unavailable.load(actor)).thenThrow(new IllegalStateException());
        var federation = new PersonalWorkService(List.of(ok,unavailable),journal);
        items.addAll(List.of(item("1",1),item("2",1)));
        var first = federation.list(actor,new Query("todo","test","erp","标题","thread",null,null,null,1, null, null, null, null, null));
        assertEquals(List.of("other"),first.unavailable());
        var second = federation.list(actor,new Query("todo",null,null,null,null,null,null,first.nextCursor(),1, null, null, null, null, null));
        assertNull(second.nextCursor());
        assertNotEquals(first.items().get(0).id(),second.items().get(0).id());
    }

    @Test void endpointBindsFiltersButNeverAcceptsCallerIdentity() throws Exception {
        var auth = mock(PlatformRequestAuthorization.class);
        when(auth.requireInteractive(any())).thenReturn(actor);
        items.addAll(List.of(item("1",1),item("2",1)));
        var prefs = mock(PersonalReportPreferences.class);
        var models = mock(PersonalWorkBriefModelService.class);
        when(prefs.get(1L)).thenReturn(new PersonalReportPreferences.Settings("milestones",true,false,List.of(),0));
        var briefing = new PersonalWorkBriefing(work,prefs,models);
        var mvc = MockMvcBuilders.standaloneSetup(new PersonalWorkController(auth,work,briefing,prefs,models)).build();
        mvc.perform(get("/api/me/work/summary?user.id=2")).andExpect(status().isOk())
                .andExpect(jsonPath("$.counts.unread").value(2))
                .andExpect(jsonPath("$.signals.count").value(2));
        mvc.perform(get("/api/me/work/brief?period=week&focused=true&user.id=2")).andExpect(status().isOk())
                .andExpect(jsonPath("$.counts.todo").value(2));
        verify(prefs,never()).get(2L);
        mvc.perform(get("/api/me/work/items?ref=1&limit=4&user.id=2")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control","private, no-store"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].ref").value("1"));
        assertEquals(0L,db.queryForObject("SELECT COUNT(*) FROM control_personal_work_event",Long.class));
    }

    @Test void twoTabsAcknowledgingTheSameVersionProduceOneReceipt() throws Exception {
        items.add(item("1", 1));
        var row = PersonalWorkService.summary(work.current(actor)).preview().get("report").get(0);
        var command = new ReadRequest(List.of(new Receipt(row.id(), "v1")), null);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(db.getDataSource()));
        var pool = Executors.newFixedThreadPool(2);
        var start = new CyclicBarrier(2);
        try {
            Callable<Void> mark = () -> {
                start.await(10, TimeUnit.SECONDS);
                tx.executeWithoutResult(status -> work.read(actor, command));
                return null;
            };
            var first = pool.submit(mark);
            var second = pool.submit(mark);
            first.get(15, TimeUnit.SECONDS);
            second.get(15, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM control_personal_work_event WHERE read_ms IS NOT NULL",Integer.class));
        assertEquals(0,PersonalWorkService.summary(work.current(actor)).counts().get("unread"));
    }

    @Test void aReadReceiptIsTheOnlyWriteAndNeverRecordsOtherVisibleItems() {
        items.addAll(List.of(item("1", 1), item("2", 1)));
        var first = PersonalWorkService.summary(work.current(actor)).preview().get("report").get(0);
        assertEquals(List.of(new PersonalWorkJournal.Event("进度1",101)), work.detail(actor,first.id()).events());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM control_personal_work_event",Integer.class));
        var read = new ReadRequest(List.of(new Receipt(first.id(),"v1")), null);
        work.read(actor,read);
        work.read(actor,read);
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM control_personal_work_event",Integer.class));
        assertEquals(1L,db.queryForObject("SELECT owner_id FROM control_personal_work_event",Long.class));
        assertEquals(1,PersonalWorkService.summary(work.current(actor)).counts().get("unread"));
        assertEquals(1,work.detail(actor,first.id()).events().size());
        db.update("UPDATE control_personal_work_event SET read_ms=NULL");
        assertEquals(2,PersonalWorkService.summary(work.current(actor)).counts().get("unread"));
        work.read(actor,read);
        assertEquals(1,PersonalWorkService.summary(work.current(actor)).counts().get("unread"));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM control_personal_work_event",Integer.class));
    }
}
