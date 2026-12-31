package com.enterprise.ai.control.work;

import com.enterprise.ai.control.work.PersonalReportPreferences.Settings;
import com.enterprise.ai.control.work.PersonalReportPreferences.Update;
import com.enterprise.ai.database.DatabaseVendor;
import com.enterprise.ai.database.SchemaManager;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class PersonalReportPreferencesTest {
    private final ObjectMapper json = new ObjectMapper();
    private final JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
    private final PersonalReportPreferences preferences = new PersonalReportPreferences(db, json);

    @BeforeEach
    void installMigration() {
        var ddl = new SchemaManager(DatabaseVendor.MYSQL).mysqlTableDdl("control_personal_report_preference");
        db.execute(ddl.split(" ENGINE=")[0]);
    }

    @AfterEach
    void close() {
        db.execute("SHUTDOWN");
    }

    @Test
    void accountsStartAtVersionZeroWithoutInsertingRowsOrLeakingAnothersSelection() {
        var defaults = new Settings("milestones", true, false, List.of(), 0L);
        assertEquals(defaults, preferences.get(1));
        assertTrue(defaults.includes("crm"));
        assertTrue(defaults.includes(null));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM control_personal_report_preference", Integer.class));

        var codes = new ArrayList<>(List.of("erp", "crm_2", "erp", "sales-test"));
        var saved = preferences.save(1, new Update("daily", false, true, codes, 0L));
        codes.clear();
        assertEquals(new Settings("daily", false, true, List.of("erp", "crm_2", "sales-test"), 1), saved);
        assertThrows(UnsupportedOperationException.class, () -> saved.projects().add("unrelated"));
        assertTrue(saved.includes("crm_2"));
        assertFalse(saved.includes("CRM_2"));
        assertFalse(saved.includes("crm"));
        assertFalse(saved.includes(null));
        assertEquals(saved, new PersonalReportPreferences(db, json).get(1));
        assertEquals(defaults, preferences.get(2));
        var other = preferences.save(2, new Update("completed", true, false, List.of(), 0L));
        assertEquals(other, preferences.get(2));
        assertEquals(saved, preferences.get(1));
        var revised = preferences.save(1, new Update("milestones", true, false, List.of(), 1L));
        assertEquals(new Settings("milestones", true, false, List.of(), 2L), revised);
        assertEquals(revised, preferences.get(1));
        assertEquals(other, preferences.get(2));
    }

    @Test
    void lostUpdatesAndStaleInsertsAreConflictsEvenAcrossIndependentServiceInstances() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        try {
            for (long version : new long[]{0L, 1L}) {
                var start = new CyclicBarrier(2);
                var attempts = List.of("daily", "completed").stream().map(mode -> pool.submit(() -> {
                    var independent = new PersonalReportPreferences(db, json);
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        return independent.save(8, new Update(mode, false, true, List.of("crm"), version));
                    } catch (ResponseStatusException stale) {
                        assertEquals(HttpStatus.CONFLICT, stale.getStatusCode());
                        return null;
                    }
                })).toList();
                List<Settings> winners = new ArrayList<>();
                for (var result : attempts) {
                    Settings settings = result.get(8, TimeUnit.SECONDS);
                    if (settings != null) winners.add(settings);
                }
                assertEquals(List.of(preferences.get(8)), winners);
                assertEquals(version + 1, winners.get(0).version());
            }
        } finally {
            pool.shutdownNow();
        }
        var stale = new Update("daily", true, false, List.of(), 1L);
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
                () -> preferences.save(9, stale)).getStatusCode());
        assertEquals(0L, preferences.get(9).version());
    }

    @Test
    void validatesProjectCodesWithoutConvertingAnInvalidFilterToAllProjects() {
        var projects = IntStream.range(0, 100).mapToObj(n -> "project-" + n + "x".repeat(86)).toList();
        assertEquals(96, projects.get(99).length());
        var saved = preferences.save(3, new Update("completed", true, false, projects, 0L));
        assertEquals(saved, preferences.get(3));
        var tooMany = new ArrayList<>(projects);
        tooMany.add("additional");
        invalid(new Update("daily", true, false, tooMany, 1L));
        invalid(new Update("daily", true, false, Arrays.asList("erp", null), 1L));
        for (String code : List.of("", " ", "*", "ERP", "x".repeat(97), "_project", "erp,hr", "erp\n", "../crm", "erp' --")) {
            invalid(new Update("daily", true, false, List.of(code), 1L));
        }
        assertEquals(saved, preferences.get(3));
        db.update("UPDATE control_personal_report_preference SET projects_json='[1]' WHERE owner_id=3");
        assertThrows(IllegalStateException.class, () -> preferences.get(3));
    }

    @Test
    void requiresACompleteCommandAndValidOwner() {
        invalid(null);
        invalid(new Update(null, true, false, List.of(), 0L));
        invalid(new Update("all", true, false, List.of(), 0L));
        invalid(new Update("daily", null, false, List.of(), 0L));
        invalid(new Update("daily", true, null, List.of(), 0L));
        invalid(new Update("daily", true, false, null, 0L));
        for (Long version : Arrays.asList(null, -1L, Long.MAX_VALUE)) {
            invalid(new Update("daily", true, false, List.of(), version));
        }
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                () -> preferences.get(0)).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                () -> preferences.save(-1, new Update("daily", true, false, List.of(), 0L))).getStatusCode());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM control_personal_report_preference", Integer.class));
    }

    @Test
    void jsonCannotChooseAnOwnerOrCoerceNumbersIntoVersionsOrProjects() throws Exception {
        String body = """
                {"mode":"daily","immediateExceptions":true,"quiet":false,"projects":["erp"],"version":0,"ownerId":99}
                """;
        var command = json.readValue(body, Update.class);
        assertEquals(new Update("daily", true, false, List.of("erp"), 0L), command);
        preferences.save(7, command);
        assertEquals(0L, preferences.get(99).version());
        assertEquals(1L, preferences.get(7).version());
        for (String invalid : List.of(body.replace(":0,", ":0.6,"), body.replace(":0,", ":\"0\","),
                body.replace("\"erp\"", "123"), body.replace("false", "\"false\""),
                body.replace("true", "1"), body.replace("[\"erp\"]", "null"))) {
            assertThrows(JsonProcessingException.class, () -> json.readValue(invalid, Update.class));
        }
    }

    private void invalid(Update update) {
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> preferences.save(3, update)).getStatusCode());
    }
}
