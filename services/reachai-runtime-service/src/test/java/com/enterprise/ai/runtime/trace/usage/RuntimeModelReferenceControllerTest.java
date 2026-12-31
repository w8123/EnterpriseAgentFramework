package com.enterprise.ai.runtime.trace.usage;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.Set;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class RuntimeModelReferenceControllerTest {
    @Test void onlyCurrentDraftActiveAndPinnedVersionsContribute() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("""
                CREATE TABLE runtime_agent(id varchar, name varchar, project_code varchar, active_config_version_id bigint);
                CREATE TABLE runtime_agent_config_version(id bigint,agent_id varchar,status varchar,version_no int,model_instance_id varchar,config_json varchar);
                CREATE TABLE runtime_workflow(id varchar,name varchar,project_code varchar,status varchar,
                        default_model_instance_id varchar,default_resource_config_json varchar,graph_spec_json varchar);
                CREATE TABLE runtime_workflow_version(id bigint,workflow_id varchar,status varchar,
                        graph_spec_snapshot_json varchar,snapshot_json varchar);
                CREATE TABLE runtime_agent_workflow_tool(agent_id varchar,agent_config_version_id bigint,
                        workflow_id varchar,workflow_version_id bigint,enabled int);
                INSERT INTO runtime_agent VALUES ('a','助手','p',1);
                INSERT INTO runtime_agent_config_version VALUES
                        (1,'a','ACTIVE',1,'ma','{"modelSelection":{"mode":"LIMITED","modelInstanceIds":["ma","mc"]}}'),
                        (2,'a','DRAFT',2,'obsolete',null),
                        (3,'a','DRAFT',3,'mb','{"modelSelection":{"mode":"ALL"}}'),(4,'a','ARCHIVED',4,'historical',null);
                INSERT INTO runtime_workflow VALUES ('w','审批','p','ACTIVE','ma','{"nested":{"rerankModelInstanceId":"mr"}}',
                        '{"nodes":[{"config":{"modelInstanceId":"mb"}},{"config":{"modelInstanceId":"mb",
                         "body":{"nodes":[{"config":{"modelInstanceId":"payload"}}]},
                         "subGraph":{"nodes":[{"config":{"modelInstanceId":"not-a-workflow"}}]}}}],"inputSchema":{"modelInstanceId":"ignore"}}'),
                        ('broken','异常','p','DRAFT','ma',null,'{');
                INSERT INTO runtime_workflow_version VALUES (1,'w','ACTIVE','{}','{"defaultModelInstanceId":"live"}'),
                        (2,'w','RETIRED','{"nodes":[{"config":{"modelInstanceId":"pin"}}]}','{}'),
                        (3,'w','RETIRED','{}','{"defaultModelInstanceId":"ignore"}');
                INSERT INTO runtime_agent_workflow_tool VALUES ('a',1,'w',2,1);
                """);
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(RuntimeModelReferenceMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(config);
        try (var session = factory.getObject().openSession()) {
            var controller = new RuntimeModelReferenceController(session.getMapper(RuntimeModelReferenceMapper.class), new ObjectMapper());
            assertEquals(401, controller.references(new MockHttpServletRequest()).getStatusCode().value());
            var bindings = controller.collect();
            assertEquals(6, bindings.size());
            assertEquals(Set.of("ma", "mb", "mc"), bindings.stream().filter(row -> row.kind().equals("AGENT"))
                    .flatMap(row -> row.modelIds().stream()).collect(java.util.stream.Collectors.toSet()));
            assertEquals(Set.of("ma", "mb", "mr", "live", "pin"), bindings.stream().filter(row -> row.id().equals("w"))
                    .flatMap(row -> row.modelIds().stream()).collect(java.util.stream.Collectors.toSet()));
            assertFalse(bindings.stream().filter(row -> row.id().equals("broken")).findFirst().orElseThrow().complete());
        }
    }
}
