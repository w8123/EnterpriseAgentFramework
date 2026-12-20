package com.enterprise.ai.database;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.transaction.TransactionManagerCustomizers;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionManager;
import org.springframework.transaction.support.DelegatingTransactionDefinition;

import javax.sql.DataSource;

/** DM JDBC maps REPEATABLE_READ to READ_COMMITTED. Preserve the requested snapshot. */
@AutoConfiguration(after = DataSourceAutoConfiguration.class, before = DataSourceTransactionManagerAutoConfiguration.class)
@ConditionalOnClass(JdbcTransactionManager.class)
@ConditionalOnSingleCandidate(DataSource.class)
@ConditionalOnProperty(name = "spring.datasource.driver-class-name", havingValue = "dm.jdbc.driver.DmDriver")
public class DmTransactionConfiguration {
    @Bean
    @ConditionalOnMissingBean(TransactionManager.class)
    JdbcTransactionManager transactionManager(DataSource source, ObjectProvider<TransactionManagerCustomizers> customizers) {
        var manager = new SnapshotTransactionManager(source);
        customizers.ifAvailable(c -> c.customize(manager));
        return manager;
    }

    static final class SnapshotTransactionManager extends JdbcTransactionManager {
        SnapshotTransactionManager(DataSource source) {
            super(source);
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            if (definition.getIsolationLevel() == TransactionDefinition.ISOLATION_REPEATABLE_READ) {
                definition = new DelegatingTransactionDefinition(definition) {
                    @Override
                    public int getIsolationLevel() {
                        return ISOLATION_SERIALIZABLE;
                    }
                };
            }
            super.doBegin(transaction, definition);
        }
    }
}
