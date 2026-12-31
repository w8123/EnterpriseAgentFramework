package com.enterprise.ai.control.prompt;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.database.DatabaseVendor;
import com.enterprise.ai.database.SchemaManager;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.util.UUID;

/** Isolated registry with the baseline schema, real mappers and Spring transaction boundaries. */
public final class PromptRegistryFixture implements BeforeEachCallback, AfterEachCallback {
    private static final String TEMPLATE_DDL = table("control_prompt_template");
    private static final String VERSION_DDL = table("control_prompt_version");

    private static String table(String name) {
        return new SchemaManager(DatabaseVendor.MYSQL).mysqlTableDdl(name).split(" ENGINE=")[0];
    }

    private final DriverManagerDataSource source = new DriverManagerDataSource(
            "jdbc:h2:mem:prompts_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
    final JdbcTemplate jdbc = new JdbcTemplate(source);
    private SqlSessionTemplate sql;

    @Override
    public void beforeEach(ExtensionContext context) throws Exception {
        jdbc.execute(TEMPLATE_DDL);
        jdbc.execute(VERSION_DDL);
        var configuration = new MybatisConfiguration();
        configuration.addMapper(ControlPromptTemplateMapper.class);
        configuration.addMapper(ControlPromptVersionMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(configuration);
        sql = new SqlSessionTemplate(factory.getObject());
    }

    public ControlPromptRegistryService service(ObjectMapper json) {
        var target = new ControlPromptRegistryService(sql.getMapper(ControlPromptTemplateMapper.class),
                sql.getMapper(ControlPromptVersionMapper.class), json);
        var proxy = new ProxyFactory(target);
        TransactionManager manager = new DataSourceTransactionManager(source);
        proxy.addAdvice(new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource()));
        return (ControlPromptRegistryService) proxy.getProxy();
    }

    @Override
    public void afterEach(ExtensionContext context) {
        jdbc.execute("SHUTDOWN");
    }
}
