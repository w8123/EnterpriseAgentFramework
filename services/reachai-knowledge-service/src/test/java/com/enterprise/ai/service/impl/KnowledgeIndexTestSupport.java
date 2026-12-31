package com.enterprise.ai.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.config.MyBatisPlusConfig;
import com.enterprise.ai.embedding.EmbeddingService;
import com.enterprise.ai.pipeline.document.job.DocumentImportPublicationGuard;
import com.enterprise.ai.pipeline.document.job.DocumentIndexExecutionStore;
import com.enterprise.ai.pipeline.document.job.DocumentIndexTargetSnapshot;
import com.enterprise.ai.pipeline.step.MetadataPersistStep;
import com.enterprise.ai.pipeline.step.VectorStoreStep;
import com.enterprise.ai.repository.*;
import com.enterprise.ai.support.KnowledgeQueryTestDatabase;
import com.enterprise.ai.vector.VectorService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

final class KnowledgeIndexTestSupport {
    static KnowledgeIndexWriteService.WorkflowUpsertCommand workflowText(
            String kb, String fileId, String title, String... chunks) {
        String text = String.join("\n\n", chunks);
        return new KnowledgeIndexWriteService.WorkflowUpsertCommand(kb, fileId, title, text,
                DocumentIndexTargetSnapshot.hash(title + "\0" + text), java.util.List.of(chunks));
    }

    static KnowledgeBaseLifecycleService baseLifecycle(KnowledgeQueryTestDatabase db, VectorService vectors,
            KnowledgeFileDeletionService deletion) {
        return baseLifecycle(db, vectors, org.mockito.Mockito.mock(EmbeddingService.class), deletion);
    }

    static KnowledgeBaseLifecycleService baseLifecycle(KnowledgeQueryTestDatabase db, VectorService vectors,
            EmbeddingService embeddings, KnowledgeFileDeletionService deletion) {
        var manager = new DataSourceTransactionManager(db.jdbc().getDataSource());
        var store = collectionStore(db);
        return new KnowledgeBaseLifecycleService(db.mapper(KnowledgeBaseRepository.class), deletion, store, vectors, embeddings, manager);
    }

    static KnowledgeCollectionLifecycleStore collectionStore(KnowledgeQueryTestDatabase db) {
        return new KnowledgeCollectionLifecycleStore(db.mapper(KnowledgeCollectionLifecycleRepository.class),
                db.mapper(KnowledgeBaseRepository.class), db.mapper(ChunkRepository.class),
                new DataSourceTransactionManager(db.jdbc().getDataSource()));
    }

    static org.mybatis.spring.SqlSessionTemplate session(javax.sql.DataSource source,
            org.apache.ibatis.plugin.Interceptor... observers) throws Exception {
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        var global = GlobalConfigUtils.defaults().setMetaObjectHandler(new MyBatisPlusConfig().metaObjectHandler());
        GlobalConfigUtils.setGlobalConfig(config, global);
        for (var mapper : java.util.List.of(KnowledgeBaseRepository.class, FileInfoRepository.class,
                ChunkRepository.class, DocumentImportJobRepository.class, DocumentIndexExecutionRepository.class,
                KnowledgeCollectionLifecycleRepository.class)) {
            config.addMapper(mapper);
        }
        for (var observer : observers) config.addInterceptor(observer);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(config);
        factory.setGlobalConfig(global);
        return new org.mybatis.spring.SqlSessionTemplate(factory.getObject());
    }

    static DocumentIndexExecutionStore executions(org.mybatis.spring.SqlSessionTemplate session,
            org.springframework.transaction.PlatformTransactionManager manager) {
        return new DocumentIndexExecutionStore(session.getMapper(DocumentImportJobRepository.class),
                session.getMapper(DocumentIndexExecutionRepository.class),
                session.getMapper(KnowledgeBaseRepository.class), session.getMapper(FileInfoRepository.class),
                session.getMapper(ChunkRepository.class), manager);
    }

    static DocumentIndexExecutionStore executions(KnowledgeQueryTestDatabase db) {
        return new DocumentIndexExecutionStore(db.mapper(DocumentImportJobRepository.class),
                db.mapper(DocumentIndexExecutionRepository.class),
                db.mapper(KnowledgeBaseRepository.class), db.mapper(FileInfoRepository.class),
                db.mapper(ChunkRepository.class),
                new DataSourceTransactionManager(db.jdbc().getDataSource()));
    }

    static MetadataPersistStep metadata(KnowledgeQueryTestDatabase db, DocumentIndexExecutionStore store) {
        return new MetadataPersistStep(db.mapper(KnowledgeBaseRepository.class), db.mapper(FileInfoRepository.class),
                db.mapper(ChunkRepository.class), new ObjectMapper(),
                new DocumentImportPublicationGuard(db.mapper(DocumentImportJobRepository.class), store, deletion(db)));
    }

    static KnowledgeFileDeletionService deletion(KnowledgeQueryTestDatabase db) {
        return deletion(db, org.mockito.Mockito.mock(com.enterprise.ai.pipeline.document.artifact.DocumentArtifactStore.class));
    }

    static KnowledgeFileDeletionService deletion(KnowledgeQueryTestDatabase db,
            com.enterprise.ai.pipeline.document.artifact.DocumentArtifactStore artifacts) {
        return new KnowledgeFileDeletionService(db.mapper(KnowledgeBaseRepository.class),
                db.mapper(FileInfoRepository.class), db.mapper(ChunkRepository.class),
                db.mapper(DocumentImportJobRepository.class), db.mapper(DocumentIndexExecutionRepository.class),
                executions(db), artifacts, new DataSourceTransactionManager(db.jdbc().getDataSource()));
    }

    static KnowledgeIndexWriteService writer(KnowledgeQueryTestDatabase db, EmbeddingService embedding, VectorService vectors) {
        var store = executions(db);
        return new KnowledgeIndexWriteService(new KnowledgeBaseLookup(db.mapper(KnowledgeBaseRepository.class)),
                db.mapper(FileInfoRepository.class), db.mapper(ChunkRepository.class), embedding,
                new VectorStoreStep(vectors, store), metadata(db, store), store,
                new DataSourceTransactionManager(db.jdbc().getDataSource()));
    }
}
