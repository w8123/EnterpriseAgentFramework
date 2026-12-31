package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.database.DatabaseVendor;
import com.enterprise.ai.database.SchemaManager;
import com.enterprise.ai.runtime.internal.RuntimeSopExperience.*;
import com.enterprise.ai.runtime.internal.RuntimeFlowEvolutionService.*;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeSopExperienceTest {
    private final RuntimeFlowEvolutionService source = mock(RuntimeFlowEvolutionService.class);
    private RuntimeSopExperience service;
    private final Proposal proposal = new Proposal("orders","agent","query",4,"lookup","top","ADJUST",7,"maker");

    @BeforeEach void fixture() {
        var ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        var db = new JdbcTemplate(ds);
        db.execute(new SchemaManager(DatabaseVendor.MYSQL).mysqlTableDdl("runtime_sop_experience"));
        var overview = mock(EvolutionOverview.class);
        when(source.overviewForProjects(List.of("orders"), 7, true)).thenReturn(overview);
        when(overview.sopSuggestions()).thenReturn(List.of(new SopSuggestion("orders","agent","query",4,
                "lookup","top","ADJUST",12,"untrusted wording", "trace-1")));
        service = new RuntimeSopExperience(db, source);
    }

    @Test void onlyVerifiedEvidenceMayBeProposedAndOnlyReviewedVersionsAreUsed() {
        var p = service.propose(proposal);
        assertEquals(12, p.count());
        assertEquals("trace-1", p.traceId());
        assertFalse(p.advice().contains("untrusted"));
        assertEquals("PENDING", p.status());
        assertTrue(service.active("orders","agent","query",4,"lookup").isEmpty());
        assertThrows(Conflict.class, () -> service.propose(proposal));
        assertThrows(Conflict.class, () -> service.review(new Review("other",p.id(),1,"APPROVE","r")));
        assertThrows(IllegalArgumentException.class, () -> service.review(new Review("orders",p.id(),1,null,"r")));
        var enabled = service.review(new Review("orders",p.id(),1,"APPROVE","r"));
        assertEquals("ACTIVE", enabled.status());
        assertThrows(Conflict.class, () -> service.review(new Review("orders",p.id(),1,"REVOKE","r")));
        for (var other : List.of(service.active("other","agent","query",4,"lookup"),
                service.active("orders","other","query",4,"lookup"), service.active("orders","agent","other",4,"lookup"),
                service.active("orders","agent","query",5,"lookup"), service.active("orders","agent","query",4,"other"),
                service.list(List.of("other")), service.list(List.of()))) assertTrue(other.isEmpty());
        var hint = service.active("orders","agent","query",4,"lookup").get(0);
        service.count(hint, true);
        service.count(hint, false);
        var revoked = service.review(new Review("orders",p.id(),2,"REVOKE","r"));
        assertEquals(2, revoked.usedCount());
        assertEquals(1, revoked.matchedCount());
        assertTrue(service.active("orders","agent","query",4,"lookup").isEmpty());
        assertThrows(Conflict.class, () -> service.review(new Review("orders",p.id(),3,"APPROVE","r")));
        service.count(hint, true);
        assertEquals(List.of(revoked), service.list(null));
        var fresh = service.propose(proposal);
        assertNotEquals(p.id(), fresh.id());
        assertEquals(List.of(fresh), service.list(List.of("orders")));
        assertEquals("REVOKED", service.review(new Review("orders",fresh.id(),1,"REVOKE","r")).status());
    }

    @Test void rejectsStaleOrFabricatedEvidenceAndUnscopedLists() {
        var controller = new RuntimeSopExperienceController(service);
        assertThrows(IllegalArgumentException.class, () -> controller.list(new RuntimeSopExperienceController.Scope(false,null)));
        assertThrows(IllegalArgumentException.class, () -> service.propose(
                new Proposal("orders","agent","query",3,"lookup","top","ADJUST",7,"maker")));
        assertThrows(IllegalArgumentException.class, () -> service.propose(
                new Proposal("orders","agent","query",4,"lookup","top","FOLLOW",7,"maker")));
        assertTrue(service.list(null).isEmpty());
    }
}
