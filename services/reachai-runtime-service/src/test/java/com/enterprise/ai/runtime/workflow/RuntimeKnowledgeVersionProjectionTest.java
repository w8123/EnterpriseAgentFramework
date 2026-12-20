package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RuntimeKnowledgeVersionProjectionTest {
    @Test
    void readsOnlyCurrentAndStillBoundWorkflowGraphsInOneQuery() throws Exception {
        var source = new SingleConnectionDataSource("jdbc:h2:mem:knowledge_graphs;MODE=MySQL", true);
        try {
            var db = new JdbcTemplate(source);
            db.execute("CREATE TABLE runtime_workflow(id VARCHAR, status VARCHAR)");
            db.execute("CREATE TABLE runtime_workflow_version(id BIGINT, workflow_id VARCHAR, status VARCHAR, version VARCHAR, graph_spec_snapshot_json VARCHAR)");
            db.execute("CREATE TABLE runtime_agent(id VARCHAR, active_config_version_id BIGINT)");
            db.execute("CREATE TABLE runtime_agent_workflow_tool(agent_id VARCHAR, agent_config_version_id BIGINT, workflow_id VARCHAR, workflow_version_id BIGINT, enabled INT)");
            db.update("INSERT INTO runtime_workflow VALUES ('w','ACTIVE'),('gone','ARCHIVED')");
            db.update("INSERT INTO runtime_agent VALUES ('a',7)");
            db.update("INSERT INTO runtime_workflow_version VALUES (1,'w','ARCHIVED','v1','a'),(2,'w','ARCHIVED','v2','b'),(3,'w','ACTIVE','v3','c'),(4,'gone','ACTIVE','v1','d')");
            db.update("INSERT INTO runtime_agent_workflow_tool VALUES ('a',7,'w',1,1),('a',6,'w',2,1),('a',7,'w',2,0)");
            var config = new MybatisConfiguration();
            config.setMapUnderscoreToCamelCase(true);
            config.addMapper(RuntimeWorkflowVersionMapper.class);
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source);
            factory.setConfiguration(config);
            var mapper = new SqlSessionTemplate(factory.getObject()).getMapper(RuntimeWorkflowVersionMapper.class);
            var versions = mapper.listReferencedGraphs();
            assertEquals(List.of("c", "a"), versions.stream().map(RuntimeWorkflowVersionEntity::getGraphSpecSnapshotJson).toList());
        } finally {
            source.destroy();
        }
    }
}
