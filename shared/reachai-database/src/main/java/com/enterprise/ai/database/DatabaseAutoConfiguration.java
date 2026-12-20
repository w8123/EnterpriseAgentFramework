package com.enterprise.ai.database;

import org.apache.ibatis.mapping.DatabaseIdProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

@AutoConfiguration(beforeName = "com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration")
@ConditionalOnClass(name = "org.apache.ibatis.mapping.DatabaseIdProvider")
public class DatabaseAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    public DatabaseIdProvider reachAiDatabaseIdProvider() {
        return dataSource -> {
            try (var c = dataSource.getConnection()) {
                if ("H2".equals(c.getMetaData().getDatabaseProductName())) return null;
                return DatabaseVendor.detect(c).id;
            }
        };
    }
}
