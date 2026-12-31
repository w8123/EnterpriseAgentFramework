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
        source.setDriverClassName("org.h2.Driver");
        db = new JdbcTemplate(source);
        Path sql = Path.of("../../sql/initV2.sql");
        String init = Files.readString(Files.exists(sql) ? sql : Path.of("sql/initV2.sql"));
        for (String table : List.of("control_resource_owner", "control_resource_grant")) {
            int start = init.indexOf("CREATE TABLE IF NOT EXISTS " + table + " ");
            db.execute(init.substring(start,init.indexOf(" ENGINE=InnoDB",start)).replace(" COLLATE utf8mb4_bin",""));
        }
        String tables = init.substring(init.indexOf("CREATE TABLE IF NOT EXISTS `control_platform_user`"),
                init.indexOf("CREATE TABLE IF NOT EXISTS `control_platform_login_session`"));
        tables = tables.replaceAll("(?m)--.*$","").replaceAll("(?i) CHARACTER SET utf8mb4","")
                .replaceAll("(?i) COLLATE utf8mb4_bin","").replaceAll("(?m) ENGINE=InnoDB[^;]*;",";");
        for (String ddl : tables.split(";")) if (!ddl.isBlank()) db.execute(ddl);
        String seeds = init.substring(init.indexOf("INSERT INTO control_platform_role (role_code"),
                init.indexOf("INSERT INTO `control_platform_role_permission`",init.indexOf("INSERT INTO control_platform_role (role_code")));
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
                        List.of("PROJECT_ADMIN"),List.of(PlatformPermissions.PROJECT_MEMBER_MANAGE),
                        List.of(new PlatformPermissionGrant(PlatformPermissions.PROJECT_MEMBER_MANAGE,"PROJECT","metro"))));
        person = directory.provision("EXCEL","employee:001","张明","ACTIVE");
    }

    @AfterEach void close() { if (session!=null) session.close(); }

    @Test void resourceOwnershipAndTeamGrantsMustBeResolvedBeforeRemoval() {
        directory.saveUnit(new Unit(null,"TEAM",null,"维护组"));
        db.update("insert into control_resource_owner(resource_kind,resource_id,owner_user_id) values('AGENT','agent',?)",person);
        db.update("insert into control_resource_grant(resource_kind,resource_id,subject_type,subject_id,action_code,granted_by)"
                + " values('AGENT','agent','TEAM','1','READ',?)",person);
        assertEquals(409,assertThrows(ResponseStatusException.class,() -> directory.removeUnit(1L)).getStatusCode().value());
        assertEquals(409,assertThrows(ResponseStatusException.class,() -> directory.requireHandoverComplete(person)).getStatusCode().value());
        db.update("delete from control_resource_grant where subject_type='TEAM' and subject_id='1'");
        directory.removeUnit(1L);
        assertTrue(directory.units().isEmpty());
        db.update("update control_resource_owner set retired_at=current_timestamp where resource_id='agent'");
        directory.requireHandoverComplete(person);
    }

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

    @Test void reassociationChecksAllBusinessAccountsAndCanRepeatAfterUnbinding() {
        db.execute("create table control_business_user(id bigint primary key, display_name varchar(128), global_user_id varchar(128), status varchar(24))");
        db.execute("create table control_external_user_binding(id bigint primary key, business_user_id bigint, app_id varchar(96), external_user_id varchar(128), status varchar(24))");
        db.execute("create table control_platform_login_session(user_id bigint)");
        db.update("insert into control_business_user values (77,'张明','employee77','ACTIVE')");
        db.update("insert into control_external_user_binding values (11,77,'erp','accountA','ACTIVE'),(12,77,'crm','accountB','ACTIVE')");
        long original = directory.provision("SDK", "business:77", "张明", "ACTIVE");
        db.update("insert into control_personnel_identity(business_user_id,user_id) values(77,?)",original);
        var admin = new MockHttpServletRequest();
        admin.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE,
                new PlatformAuthenticatedSession(new PlatformPrincipal(99L,"admin","Admin"), "s", LocalDateTime.now().plusHours(1),
                        List.of("PLATFORM_ADMIN"),List.of("*"),List.of(new PlatformPermissionGrant("*","GLOBAL","*"))));
        var personnel = new PersonnelController(directory,importer,new PlatformRequestAuthorization(authorization),authorization,
                mock(PlatformAccountRoleController.class),mock(PlatformAuthAuditService.class),
                session.getMapper(PlatformUserMapper.class),mock(org.springframework.security.crypto.password.PasswordEncoder.class),access,db);
        var accounts = List.of(new PersonnelController.BoundAccount("erp","accountA"),
                new PersonnelController.BoundAccount("crm","accountB"));
        assertTrue(directory.identities().stream().noneMatch(Identity::detachable));
        db.update("insert into control_resource_owner(resource_kind,resource_id,owner_user_id) values('AGENT','a',?)",person);
        db.update("insert into control_resource_grant(resource_kind,resource_id,subject_type,subject_id,action_code,granted_by)"
                + " values('AGENT','a','USER',?,'USE',?)",Long.toString(original),person);
        assertEquals(409,assertThrows(ResponseStatusException.class, () -> personnel.associate(admin,person,
                new PersonnelController.Association(directory.revision(),77L,original,"关联",accounts))).getStatusCode().value());
        assertEquals(original,directory.identities().get(0).userId());
        db.update("delete from control_resource_grant where subject_type='USER' and subject_id=?",Long.toString(original));
        personnel.associate(admin,person,new PersonnelController.Association(directory.revision(),77L,original,"首次核对",accounts));
        assertEquals(2,directory.identities().stream().filter(Identity::detachable).count());
        var conflict = assertThrows(ResponseStatusException.class, () -> personnel.unbindIdentity(admin,person,77L,
                new PersonnelController.Disassociation(directory.revision(),"漏了一个账号",accounts.subList(0,1))));
        assertEquals(409,conflict.getStatusCode().value());
        assertEquals(person,directory.identities().get(0).userId());
        personnel.unbindIdentity(admin,person,77L,new PersonnelController.Disassociation(directory.revision(),"更正",accounts));
        long detached = directory.identities().get(0).userId();
        assertNotEquals(person,detached);
        assertTrue(directory.identities().stream().allMatch(i -> i.userId()==detached && !i.detachable()));
        personnel.associate(admin,person,new PersonnelController.Association(directory.revision(),77L,detached,"再次核对",accounts));
        assertTrue(directory.identities().stream().allMatch(i -> i.userId()==person && i.detachable()));
        assertEquals(2,db.queryForObject("select count(*) from control_platform_user where source_provider='ARCHIVED_SDK'",Integer.class));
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
