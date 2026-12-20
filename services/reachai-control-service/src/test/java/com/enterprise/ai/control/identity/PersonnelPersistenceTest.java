package com.enterprise.ai.control.identity;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.mcp.application.port.McpPlatformProjectCatalogPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;

import static com.enterprise.ai.control.identity.PersonnelDirectory.*;
import static com.enterprise.ai.control.identity.PersonnelImportService.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PersonnelPersistenceTest {
    private SqlSession session;
    private JdbcTemplate db;
    private PersonnelDirectory directory;
    private PersonnelImportService importer;
    private ProjectAccessService access;
    private ProjectMembersController controller;
    private PlatformAuthorizationService authorization;
    private MockHttpServletRequest request;
    private long person;

    @BeforeEach void setup() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:directory_"+UUID.randomUUID()
                +";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        db = new JdbcTemplate(source);
        Path sql = Path.of("../../sql/initV2.sql");
        String init = Files.readString(Files.exists(sql) ? sql : Path.of("sql/initV2.sql"));
        String tables = init.substring(init.indexOf("CREATE TABLE IF NOT EXISTS `control_platform_user`"),
                init.indexOf("CREATE TABLE IF NOT EXISTS `control_platform_login_session`"));
        tables = tables.replaceAll("(?m)--.*$","").replaceAll("(?i) CHARACTER SET utf8mb4","")
                .replaceAll("(?i) COLLATE utf8mb4_bin","").replaceAll("(?m) ENGINE=InnoDB[^;]*;",";");
        for (String ddl : tables.split(";")) if (!ddl.isBlank()) db.execute(ddl);
        String seeds = init.substring(init.indexOf("INSERT IGNORE INTO control_platform_role (role_code"),
                init.indexOf("INSERT IGNORE INTO `control_platform_role_permission`",init.indexOf("INSERT IGNORE INTO control_platform_role (role_code")));
        db.update("insert into control_platform_permission(permission_code,permission_name,resource_type,action) values('agent:read','读取','AGENT','READ')");
        for (String stmt : seeds.split(";")) if (!stmt.isBlank()) db.execute(stmt.replace(" JOIN control_platform_permission p"," CROSS JOIN control_platform_permission p"));
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        for (Class<?> type : List.of(PlatformUserMapper.class,PlatformRoleMapper.class,PlatformUserRoleMapper.class,
                PlatformPermissionMapper.class,PlatformRolePermissionMapper.class)) config.addMapper(type);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(config);
        session = factory.getObject().openSession(true);
        directory = new PersonnelDirectory(db,session.getMapper(PlatformUserMapper.class));
        access = new ProjectAccessService(db);
        var audit = mock(PlatformAuthAuditService.class);
        importer = new PersonnelImportService(directory,audit,db,new ObjectMapper());
        authorization = new PlatformAuthorizationService(session.getMapper(PlatformUserRoleMapper.class),
                session.getMapper(PlatformRoleMapper.class),session.getMapper(PlatformRolePermissionMapper.class),
                session.getMapper(PlatformPermissionMapper.class));
        org.springframework.test.util.ReflectionTestUtils.setField(authorization,"projectAccess",access);
        var projects = mock(CapabilityProjectOnboardingClient.class);
        when(projects.getProjectByCode("metro")).thenReturn(Map.of("projectCode","metro"));
        controller = new ProjectMembersController(new PlatformRequestAuthorization(authorization),audit,directory,access,
                db,projects,mock(McpPlatformProjectCatalogPort.class));
        request = new MockHttpServletRequest();
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE,
                new PlatformAuthenticatedSession(new PlatformPrincipal(99L,"operator","Operator"),"s",LocalDateTime.now().plusHours(1),
                        List.of("PROJECT_ADMIN"),List.of(ProjectAccessService.MANAGE),
                        List.of(new PlatformPermissionGrant(ProjectAccessService.MANAGE,"PROJECT","metro"))));
        person = directory.provision("EXCEL","employee:001","张明","ACTIVE");
    }

    @AfterEach void close() { if (session!=null) session.close(); }

    @Test void derivedPermissionsFollowOneAppointmentAndTeamAndCanBeSuspended() {
        directory.saveUnit(new Unit(null,"ORG",null,"运营"));
        directory.saveUnit(new Unit(null,"ORG",1L,"一部"));
        directory.saveUnit(new Unit(null,"POSITION",null,"工程师"));
        directory.saveUnit(new Unit(null,"TEAM",null,"试点"));
        directory.saveUnit(new Unit(null,"ORG",null,"研发"));
        directory.assign(person,"001","EXCEL",List.of(new Appointment(2L,null),new Appointment(5L,3L)),List.of(4L));
        var rule = new ProjectAccessService.Rule(null,"试点人员",1L,3L,4L,true,"PROJECT_VIEWER",null,true,List.of());
        controller.change(request,new ProjectMembersController.Change("metro",directory.revision(),"试点","RULE",null,null,null,rule));
        assertTrue(authorization.resolveRoleGrants(person).isEmpty());
        directory.assign(person,"001","EXCEL",List.of(new Appointment(2L,3L)),List.of(4L));
        var resolved = authorization.resolvePermissionGrants(authorization.resolveRoleGrants(person));
        assertEquals(List.of(new PlatformPermissionGrant("agent:read","PROJECT","metro")),resolved);
        assertEquals(1,controller.detail(request,"metro").members().size());
        direct("SUSPEND",null,null);
        assertTrue(authorization.resolveRoleGrants(person).isEmpty());
        direct("RESUME",null,null);
        assertEquals(1,authorization.resolveRoleGrants(person).size());
        directory.assign(person,"001","EXCEL",List.of(new Appointment(2L,3L)),List.of());
        assertTrue(authorization.resolveRoleGrants(person).isEmpty());
        assertThrows(ResponseStatusException.class,() -> directory.saveUnit(new Unit(1L,"ORG",2L,"循环")));
        assertThrows(ResponseStatusException.class,() -> directory.removeUnit(3L));
    }

    @Test void directExpiryAndDelegationStayInsideProject() {
        assertThrows(ResponseStatusException.class,() -> controller.detail(request,"other"));
        assertThrows(ResponseStatusException.class,() -> direct("ADD","PLATFORM_ADMIN",null));
        assertThrows(ResponseStatusException.class,() -> direct("ADD","PROJECT_ADMIN",null));
        assertThrows(ResponseStatusException.class,() -> direct("ADD","DEVELOPER",null));
        direct("ADD","PROJECT_VIEWER",LocalDateTime.now().plusHours(1));
        session.clearCache();
        assertEquals(1,authorization.resolveRoleGrants(person).size());
        db.update("update control_project_grant_expiry set expires_at=?",LocalDateTime.now().minusDays(1));
        assertTrue(authorization.resolveRoleGrants(person).isEmpty());
        direct("ADD","PROJECT_VIEWER",null);
        assertEquals(1,authorization.resolveRoleGrants(person).size());
        direct("REMOVE","PROJECT_VIEWER",null);
        session.clearCache();
        assertTrue(authorization.resolveRoleGrants(person).isEmpty());
    }

    @Test void projectManagersCannotModifyAnotherManagersAccess() {
        db.update("""
                insert into control_platform_user_role(user_id,role_id,scope_type,scope_value)
                select ?,id,'PROJECT','metro' from control_platform_role where role_code='PROJECT_ADMIN'
                """,person);
        for (var action : List.of("SUSPEND","RESUME","ADD","REMOVE")) {
            var denied = assertThrows(ResponseStatusException.class,() -> direct(action,"PROJECT_EDITOR",null));
            assertEquals(403,denied.getStatusCode().value());
        }
    }

    private void direct(String action,String role,LocalDateTime end) {
        controller.change(request,new ProjectMembersController.Change("metro",directory.revision(),"验证",action,person,role,end,null));
    }

    @Test void importRequiresSameRowsAndRevisionAndNeverMatchesByName() {
        var rows = List.of(new Row("002","张明","运营/一部","主管","试点"));
        var preview = importer.process(new Batch(rows,null),"EXCEL",false,null);
        assertEquals("CREATE",preview.rows().get(0).action());
        assertThrows(ResponseStatusException.class,() -> importer.process(
                new Batch(List.of(new Row("003","张明","","","")),preview.revision()),"EXCEL",true,null));
        importer.process(new Batch(rows,preview.revision()),"EXCEL",true,null);
        assertEquals(2,directory.people().size());
        assertEquals(4,directory.units().size());
        assertEquals("SKIP",importer.process(new Batch(rows,null),"EXCEL",false,null).rows().get(0).action());
        assertEquals("ERROR",importer.process(new Batch(rows,null),"IAM",false,null).rows().get(0).action());
        assertThrows(ResponseStatusException.class,() -> importer.process(new Batch(rows,preview.revision()),"EXCEL",true,null));
        assertThrows(ResponseStatusException.class,() -> PersonnelIamController.verify("Bearer ignored",""));
        assertThrows(ResponseStatusException.class,() -> PersonnelIamController.verify(null,"0".repeat(64)));
    }

    @Test void iamAuthenticatesBatchesAndReplaysDoNotCreateDuplicates() throws Exception {
        var endpoint = new PersonnelIamController(importer);
        String token = java.util.UUID.randomUUID().toString();
        var hash = java.security.MessageDigest.getInstance("SHA-256").digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        org.springframework.test.util.ReflectionTestUtils.setField(endpoint,"digest",java.util.HexFormat.of().formatHex(hash));
        var rows = List.of(new Row("008","韩晓","运营/一部","值班员","早班"));
        var input = new Batch(rows,null);
        assertThrows(ResponseStatusException.class,() -> endpoint.preview("Bearer " + token + "x",input));
        var preview = endpoint.preview("Bearer " + token,input);
        assertEquals("CREATE",preview.rows().get(0).action());
        var change = new Batch(rows,preview.revision());
        endpoint.confirm("Bearer " + token,change);
        assertThrows(ResponseStatusException.class,() -> endpoint.confirm("Bearer " + token,change));
        assertEquals("SKIP",endpoint.preview("Bearer " + token,input).rows().get(0).action());
        assertEquals(2,directory.people().size());
        assertTrue(directory.profiles().stream().anyMatch(p -> "IAM".equals(p.origin()) && "008".equals(p.employeeNo())));
    }

    @Test void sdkDoesNotBorrowAnExistingPersonAndDisabledPersonCannotReturn() {
        var b = new BusinessUserEntity();
        b.setId(77L);
        b.setDisplayName("张明");
        directory.bindBusiness(b);
        directory.bindBusiness(b);
        assertEquals(2,directory.people().size());
        var user = db.queryForObject("select user_id from control_personnel_identity where business_user_id=77",Long.class);
        assertNotEquals(person,user);
        db.update("update control_platform_user set status='INACTIVE' where id=?",user);
        assertThrows(BusinessUserSyncService.BusinessUserDisabledException.class,() -> directory.bindBusiness(b));
    }
}
