package com.enterprise.ai.bizindex.service;

import com.enterprise.ai.bizindex.domain.dto.*;
import com.enterprise.ai.bizindex.repository.*;
import com.enterprise.ai.bizindex.service.impl.*;
import com.enterprise.ai.bizindex.template.BizSchema;
import com.enterprise.ai.bizindex.vector.BizVectorService;
import com.enterprise.ai.client.ModelServiceClient;
import com.enterprise.ai.embedding.EmbeddingService;
import com.enterprise.ai.support.KnowledgeQueryTestDatabase;
import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static org.mockito.Mockito.mock;

public abstract class BizIndexFixture {
    protected static final String TENANT = "platform-a";
    protected static final String CODE = "orders_idx";
    protected static final BizIndexAccess.Project PROJECT = new BizIndexAccess.Project(10, "orders");
    protected static final String FIELDS = """
            {"fields":[
                {"name":"title","type":"string","required":true,"semantic":true,"keyword":true,"weight":4},
                {"name":"price","type":"number","filterable":true},
                {"name":"listed","type":"boolean","filterable":true},
                {"name":"day","type":"date","filterable":true},
                {"name":"sku","type":"string","keyword":true,"filterable":true}]}
            """;
    protected KnowledgeQueryTestDatabase db;
    protected EmbeddingService embeddings;
    protected BizVectorService vectors;
    protected ModelServiceClient models;
    protected BusinessIndexRepository indexes;
    protected BusinessIndexRecordRepository records;
    protected BizIndexServiceImpl service;
    protected BizIndexDataServiceImpl ingest;
    protected BizIndexProjector worker;
    protected BizIndexSearchServiceImpl search;
    protected BizTaskStore tasks;

    @BeforeEach
    protected void setup() throws Exception {
        db = new KnowledgeQueryTestDatabase(List.of("knowledge_business_index", "knowledge_business_index_record",
                "knowledge_business_index_field", "knowledge_business_index_projection", "knowledge_business_index_cleanup"),
                BusinessIndexRepository.class, BusinessIndexRecordRepository.class);
        embeddings = mock(EmbeddingService.class);
        vectors = mock(BizVectorService.class);
        models = mock(ModelServiceClient.class);
        indexes = db.mapper(BusinessIndexRepository.class);
        records = db.mapper(BusinessIndexRecordRepository.class);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(db.jdbc().getDataSource()));
        var access = new BizIndexAccess(indexes);
        var projections = new BizProjectionStore(db.jdbc());
        tasks = new BizTaskStore(db.jdbc());
        service = new BizIndexServiceImpl(indexes, records, projections, access, embeddings, tx);
        ingest = new BizIndexDataServiceImpl(indexes, records, projections, access, tx);
        worker = new BizIndexProjector(indexes, records, projections, tasks, tx, embeddings, vectors, new SimpleMeterRegistry());
        search = new BizIndexSearchServiceImpl(indexes, access, new BizSearchStore(db.jdbc()), vectors, embeddings, models);
    }

    @AfterEach
    protected void close() { if (db != null) db.close(); }

    protected BizIndexRequest request() {
        var request = new BizIndexRequest();
        request.setIndexCode(CODE);
        request.setIndexName("订单");
        request.setProjectId(PROJECT.id());
        request.setProjectCode(PROJECT.code());
        request.setTenantId("business-a");
        request.setSourceSystem("system");
        request.setTextTemplate("订单：{title}");
        request.setFieldSchema(FIELDS);
        request.setEmbeddingModelInstanceId("embedding-selected");
        request.setDimension(2);
        request.setSdkWriteEnabled(true);
        request.setSdkSearchEnabled(true);
        return request;
    }

    protected BizIndexRequest updateRequest() {
        var current = indexes.byCode(CODE);
        var form = request();
        form.setExpectedSdkWriteEnabled(current.getSdkWriteEnabled());
        form.setExpectedSdkSearchEnabled(current.getSdkSearchEnabled());
        return form;
    }

    protected static JsonNode row(String id, int revision, String title, int price) {
        return BizSchema.decode("""
                {"bizId":"%s","revision":%d,"fields":{"title":"%s","price":%d,"sku":"SKU-%s","listed":true,"day":"2026-05-10"}}
                """.formatted(id, revision, title, price, id), JsonNode.class);
    }

    protected BizReceipts.Write write(JsonNode... nodes) {
        return ingest.write(PROJECT, CODE, List.of(nodes), false);
    }

    protected String active() { return indexes.byCode(CODE).getCollectionName(); }
}
