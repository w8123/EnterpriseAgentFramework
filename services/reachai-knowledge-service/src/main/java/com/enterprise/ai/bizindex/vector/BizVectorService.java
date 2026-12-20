package com.enterprise.ai.bizindex.vector;

import com.enterprise.ai.vector.MilvusTextTruncator;
import com.enterprise.ai.vector.VectorSearchRequest;
import com.enterprise.ai.vector.VectorSearchResult;
import com.fasterxml.jackson.core.io.JsonStringEncoder;
import io.milvus.client.MilvusServiceClient;
import io.milvus.grpc.DataType;
import io.milvus.grpc.DescribeCollectionResponse;
import io.milvus.grpc.DescribeIndexResponse;
import io.milvus.grpc.ErrorCode;
import io.milvus.grpc.FieldSchema;
import io.milvus.grpc.MutationResult;
import io.milvus.grpc.SearchResults;
import io.milvus.param.IndexType;
import io.milvus.param.MetricType;
import io.milvus.param.R;
import io.milvus.param.RetryParam;
import io.milvus.param.RpcStatus;
import io.milvus.param.collection.CollectionSchemaParam;
import io.milvus.param.collection.CreateCollectionParam;
import io.milvus.param.collection.DescribeCollectionParam;
import io.milvus.param.collection.DropCollectionParam;
import io.milvus.param.collection.FieldType;
import io.milvus.param.collection.HasCollectionParam;
import io.milvus.param.collection.LoadCollectionParam;
import io.milvus.param.dml.DeleteParam;
import io.milvus.param.dml.InsertParam;
import io.milvus.param.dml.SearchParam;
import io.milvus.param.dml.UpsertParam;
import io.milvus.param.index.CreateIndexParam;
import io.milvus.param.index.DescribeIndexParam;
import io.milvus.response.SearchResultsWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 业务索引专用的 Milvus 向量服务 —— 与知识库的 VectorService 隔离。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BizVectorService {

    private static final List<String> DEFAULT_OUTPUT_FIELDS = List.of(
            "id", "biz_id", "content", "owner_user_id", "owner_org_id", "biz_type");

    private final MilvusServiceClient milvusClient;
    private final Map<String, Set<String>> schemaFieldsCache = new ConcurrentHashMap<>();

    public void ensureCollection(String collectionName, int dimension) {
        if (collectionExists(collectionName)) {
            R<DescribeIndexResponse> indexes = milvusClient.describeIndex(
                    DescribeIndexParam.newBuilder().withCollectionName(collectionName).build());
            boolean missing = indexes != null && (Objects.equals(indexes.getStatus(), 700)
                    || Objects.equals(indexes.getStatus(), ErrorCode.IndexNotExist.getNumber()));
            if (!missing) {
                requireSuccess(indexes, "describe business index");
                if (indexes.getData() == null) {
                    throw new IllegalStateException("Milvus describe business index returned no data");
                }
                missing = indexes.getData().getIndexDescriptionsList().stream()
                        .noneMatch(index -> "vector".equals(index.getFieldName()));
            }
            if (missing) {
                createVectorIndex(collectionName);
            }
            loadCollection(collectionName);
            return;
        }

        FieldType idField = FieldType.newBuilder()
                .withName("id").withDataType(DataType.VarChar)
                .withMaxLength(128).withPrimaryKey(true).withAutoID(false)
                .build();

        FieldType bizIdField = FieldType.newBuilder()
                .withName("biz_id").withDataType(DataType.VarChar).withMaxLength(128)
                .build();

        FieldType contentField = FieldType.newBuilder()
                .withName("content").withDataType(DataType.VarChar).withMaxLength(8192)
                .build();

        FieldType ownerUserIdField = FieldType.newBuilder()
                .withName("owner_user_id").withDataType(DataType.VarChar).withMaxLength(64)
                .build();

        FieldType ownerOrgIdField = FieldType.newBuilder()
                .withName("owner_org_id").withDataType(DataType.VarChar).withMaxLength(64)
                .build();

        FieldType bizTypeField = FieldType.newBuilder()
                .withName("biz_type").withDataType(DataType.VarChar).withMaxLength(64)
                .build();

        FieldType vectorField = FieldType.newBuilder()
                .withName("vector").withDataType(DataType.FloatVector).withDimension(dimension)
                .build();

        CollectionSchemaParam schema = CollectionSchemaParam.newBuilder()
                .addFieldType(idField)
                .addFieldType(bizIdField)
                .addFieldType(contentField)
                .addFieldType(ownerUserIdField)
                .addFieldType(ownerOrgIdField)
                .addFieldType(bizTypeField)
                .addFieldType(vectorField)
                .build();

        R<RpcStatus> createResult = milvusClient.withRetry(RetryParam.newBuilder().withMaxRetryTimes(1).build())
                .createCollection(CreateCollectionParam.newBuilder()
                        .withCollectionName(collectionName)
                        .withSchema(schema)
                        .build());
        requireSuccess(createResult, "create business index collection " + collectionName);

        schemaFieldsCache.put(collectionName, Set.of(
                "id", "biz_id", "content", "owner_user_id", "owner_org_id", "biz_type", "vector"));
        createVectorIndex(collectionName);
        loadCollection(collectionName);

        log.info("Business index collection {} created and loaded", collectionName);
    }

    /**
     * 批量幂等写入业务索引向量（按 UTF-8 字节安全截断 content，并自动兼容旧集合附加标量列）。
     */
    public void upsert(String collectionName,
                       List<String> ids,
                       List<String> bizIds,
                       List<String> contents,
                       List<String> ownerUserIds,
                       List<String> ownerOrgIds,
                       List<String> bizTypes,
                       List<List<Float>> vectors) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        List<String> safeContents = contents.stream()
                .map(MilvusTextTruncator::truncateContent)
                .toList();
        List<String> safeBizIds = bizIds.stream()
                .map(v -> MilvusTextTruncator.truncateUtf8(v, 128))
                .toList();
        List<String> safeOwners = ownerUserIds.stream()
                .map(v -> MilvusTextTruncator.truncateUtf8(v, 64))
                .toList();
        List<String> safeOrgs = ownerOrgIds.stream()
                .map(v -> MilvusTextTruncator.truncateUtf8(v, 64))
                .toList();
        List<String> safeBizTypes = bizTypes.stream()
                .map(v -> MilvusTextTruncator.truncateUtf8(v, 64))
                .toList();

        Set<String> schemaFields = resolveSchemaFields(collectionName);
        List<InsertParam.Field> fields = new ArrayList<>();
        fields.add(new InsertParam.Field("id", ids));
        fields.add(new InsertParam.Field("biz_id", safeBizIds));
        if (schemaFields.contains("record_type")) {
            fields.add(new InsertParam.Field("record_type", Collections.nCopies(ids.size(), "FIELD")));
        }
        fields.add(new InsertParam.Field("content", safeContents));
        fields.add(new InsertParam.Field("owner_user_id", safeOwners));
        fields.add(new InsertParam.Field("owner_org_id", safeOrgs));
        fields.add(new InsertParam.Field("biz_type", safeBizTypes));
        if (schemaFields.contains("file_name")) {
            fields.add(new InsertParam.Field("file_name", Collections.nCopies(ids.size(), "")));
        }
        fields.add(new InsertParam.Field("vector", vectors));

        R<MutationResult> result = milvusClient.withRetry(RetryParam.newBuilder().withMaxRetryTimes(1).build())
                .upsert(UpsertParam.newBuilder()
                        .withCollectionName(collectionName)
                        .withFields(fields)
                        .build());
        requireSuccess(result, "upsert business index vectors");
        log.info("Upserted {} vectors into business index {}", ids.size(), collectionName);
    }

    public List<VectorSearchResult> search(VectorSearchRequest request) {
        List<String> outputFields = request.getOutputFields() != null
                ? request.getOutputFields()
                : DEFAULT_OUTPUT_FIELDS;

        SearchParam.Builder builder = SearchParam.newBuilder()
                .withCollectionName(request.getCollectionName())
                .withMetricType(MetricType.COSINE)
                .withTopK(request.getTopK())
                .withVectors(List.of(request.getQueryVector()))
                .withVectorFieldName("vector")
                .withOutFields(outputFields)
                .withParams("{\"nprobe\":16}");

        if (request.getFilterExpression() != null && !request.getFilterExpression().isEmpty()) {
            builder.withExpr(request.getFilterExpression());
        }

        SearchParam searchParam = builder.build();
        R<SearchResults> response = milvusClient.search(searchParam);
        if (!succeeded(response)) {
            log.warn("Milvus business index search on {} failed (status={}); loading collection and retrying once",
                    request.getCollectionName(), response == null ? "missing" : response.getStatus());
            try {
                loadCollection(request.getCollectionName());
            } catch (RuntimeException loadFailed) {
                log.warn("Milvus load business index collection {} before retry failed: {}",
                        request.getCollectionName(), loadFailed.getMessage());
            }
            response = milvusClient.search(searchParam);
        }
        requireSuccess(response, "search business index");

        SearchResultsWrapper wrapper = new SearchResultsWrapper(response.getData().getResults());
        List<VectorSearchResult> results = new ArrayList<>();

        if (wrapper.getRowRecords(0) == null) {
            return results;
        }

        for (int i = 0; i < wrapper.getRowRecords(0).size(); i++) {
            SearchResultsWrapper.IDScore idScore = wrapper.getIDScore(0).get(i);
            Map<String, Object> fieldMap = new HashMap<>();
            var row = wrapper.getRowRecords(0).get(i);
            for (String fieldName : row.getFieldValues().keySet()) {
                fieldMap.put(fieldName, row.get(fieldName));
            }
            results.add(VectorSearchResult.builder()
                    .id(String.valueOf(idScore.getStrID()))
                    .score(idScore.getScore())
                    .fields(fieldMap)
                    .build());
        }
        return results;
    }

    public void deleteByBizId(String collectionName, String bizId) {
        if (bizId == null || bizId.isBlank()) {
            throw new IllegalArgumentException("bizId is required");
        }
        deleteByBizIds(collectionName, List.of(bizId));
    }

    public void deleteByBizIds(String collectionName, Collection<String> bizIds) {
        if (bizIds == null || bizIds.isEmpty()) {
            return;
        }
        String expr;
        if (bizIds.size() == 1) {
            String single = bizIds.iterator().next();
            expr = "biz_id == \"" + escapeFilterLiteral(single) + "\"";
        } else {
            StringJoiner joiner = new StringJoiner("\", \"", "biz_id in [\"", "\"]");
            for (String bizId : bizIds) {
                if (bizId != null && !bizId.isBlank()) {
                    joiner.add(escapeFilterLiteral(bizId));
                }
            }
            expr = joiner.toString();
        }
        R<MutationResult> result = milvusClient.delete(DeleteParam.newBuilder()
                .withCollectionName(collectionName)
                .withExpr(expr)
                .build());
        if (result != null && !Objects.equals(result.getStatus(), R.Status.Success.getCode())
                && !collectionExists(collectionName)) {
            return;
        }
        requireSuccess(result, "delete business index vectors");
    }

    public void dropCollection(String collectionName) {
        schemaFieldsCache.remove(collectionName);
        if (!collectionExists(collectionName)) {
            return;
        }
        requireSuccess(milvusClient.withRetry(RetryParam.newBuilder().withMaxRetryTimes(1).build())
                .dropCollection(DropCollectionParam.newBuilder().withCollectionName(collectionName).build()),
                "drop business index collection");
        log.info("Dropped business index collection {}", collectionName);
    }

    public static String escapeFilterLiteral(String value) {
        if (value == null) {
            return "";
        }
        return new String(JsonStringEncoder.getInstance().quoteAsString(value));
    }

    private void createVectorIndex(String collectionName) {
        requireSuccess(milvusClient.createIndex(CreateIndexParam.newBuilder()
                .withCollectionName(collectionName)
                .withFieldName("vector")
                .withIndexType(IndexType.IVF_FLAT)
                .withMetricType(MetricType.COSINE)
                .withExtraParam("{\"nlist\":1024}")
                .build()), "create business index");
    }

    private void loadCollection(String collectionName) {
        requireSuccess(milvusClient.loadCollection(
                LoadCollectionParam.newBuilder().withCollectionName(collectionName).build()),
                "load business index collection");
    }

    private boolean collectionExists(String collectionName) {
        R<Boolean> result = milvusClient.hasCollection(
                HasCollectionParam.newBuilder().withCollectionName(collectionName).build());
        requireSuccess(result, "check business index collection");
        if (result.getData() == null) {
            throw new IllegalStateException("Milvus business index collection existence returned no result");
        }
        return result.getData();
    }

    private Set<String> resolveSchemaFields(String collectionName) {
        Set<String> cached = schemaFieldsCache.get(collectionName);
        if (cached != null) {
            return cached;
        }
        R<DescribeCollectionResponse> described = milvusClient.describeCollection(
                DescribeCollectionParam.newBuilder().withCollectionName(collectionName).build());
        if (!succeeded(described) || described.getData() == null || !described.getData().hasSchema()) {
            return Set.of("id", "biz_id", "content", "owner_user_id", "owner_org_id", "biz_type", "vector");
        }
        Set<String> fields = described.getData().getSchema().getFieldsList().stream()
                .map(FieldSchema::getName)
                .collect(Collectors.toUnmodifiableSet());
        schemaFieldsCache.put(collectionName, fields);
        return fields;
    }

    private static boolean succeeded(R<?> result) {
        return result != null && result.getException() == null
                && Objects.equals(result.getStatus(), R.Status.Success.getCode());
    }

    private static void requireSuccess(R<?> result, String operation) {
        if (result == null || result.getException() != null
                || !Objects.equals(result.getStatus(), R.Status.Success.getCode())) {
            throw new IllegalStateException("Milvus " + operation + " failed (status="
                    + (result == null ? "missing" : result.getStatus()) + ")",
                    result == null ? null : result.getException());
        }
    }
}
