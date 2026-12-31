package com.enterprise.ai.bizindex.vector;

import com.enterprise.ai.vector.VectorSearchResult;
import io.milvus.client.MilvusServiceClient;
import io.milvus.common.clientenum.ConsistencyLevelEnum;
import io.milvus.grpc.DataType;
import io.milvus.grpc.ErrorCode;
import io.milvus.param.*;
import io.milvus.param.collection.*;
import io.milvus.param.dml.*;
import io.milvus.param.index.CreateIndexParam;
import io.milvus.param.index.DescribeIndexParam;
import io.milvus.response.SearchResultsWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** Milvus holds opaque generation-specific identifiers and embeddings only. */
@Service
@RequiredArgsConstructor
public class BizVectorService {
    private final MilvusServiceClient milvusClient;

    public void ensureCollection(String name, int dimension) {
        if (!exists(name)) {
            var schema = CollectionSchemaParam.newBuilder()
                    .addFieldType(FieldType.newBuilder().withName("id").withDataType(DataType.VarChar)
                            .withMaxLength(64).withPrimaryKey(true).withAutoID(false).build())
                    .addFieldType(FieldType.newBuilder().withName("vector").withDataType(DataType.FloatVector)
                            .withDimension(dimension).build()).build();
            var result = milvusClient.createCollection(CreateCollectionParam.newBuilder()
                    .withCollectionName(name).withSchema(schema).build());
            if (!success(result) && !exists(name)) require(result);
        }
        var response = milvusClient.describeIndex(DescribeIndexParam.newBuilder().withCollectionName(name).build());
        boolean missing = response != null && (Objects.equals(response.getStatus(), 700)
                || Objects.equals(response.getStatus(), ErrorCode.IndexNotExist.getNumber()));
        if (!missing) {
            require(response);
            missing = response.getData().getIndexDescriptionsList().stream()
                    .noneMatch(item -> "vector".equals(item.getFieldName()));
        }
        if (missing) {
            require(milvusClient.createIndex(CreateIndexParam.newBuilder()
                    .withCollectionName(name).withFieldName("vector").withIndexType(IndexType.IVF_FLAT)
                    .withMetricType(MetricType.COSINE).withExtraParam("{\"nlist\":1024}").build()));
        }
        load(name);
    }

    public void upsert(String name, List<String> ids, List<List<Float>> vectors) {
        checkName(name);
        var response = milvusClient.upsert(UpsertParam.newBuilder().withCollectionName(name)
                .withFields(List.of(new InsertParam.Field("id", ids), new InsertParam.Field("vector", vectors))).build());
        require(response);
        var data = response.getData();
        if (data == null || data.getErrIndexCount() != 0
                || Math.max(data.getUpsertCnt(), data.getSuccIndexCount()) != ids.size()) {
            throw new IllegalStateException("Incomplete business vector upsert");
        }
    }

    public List<VectorSearchResult> search(String name, List<Float> query, int limit, List<String> restrictTo,
                                           long deadlineNanos) {
        checkName(name);
        var search = SearchParam.newBuilder().withCollectionName(name).withMetricType(MetricType.COSINE)
                .withConsistencyLevel(ConsistencyLevelEnum.STRONG).withTopK(limit)
                .withVectors(List.of(query)).withVectorFieldName("vector").withParams("{\"nprobe\":16}");
        if (restrictTo != null) {
            if (restrictTo.isEmpty()) return List.of();
            restrictTo.forEach(BizVectorService::checkId);
            search.withExpr("id in [\"" + String.join("\",\"", restrictTo) + "\"]");
        }
        var param = search.build();
        var response = milvusClient.withTimeout(remainingMillis(deadlineNanos), TimeUnit.MILLISECONDS).search(param);
        if (!success(response)) {
            long remaining = remainingMillis(deadlineNanos);
            if (remaining < 1_000L) throw new IllegalStateException("Insufficient time to reload business vectors");
            require(milvusClient.withTimeout(remaining, TimeUnit.MILLISECONDS)
                    .loadCollection(LoadCollectionParam.newBuilder().withCollectionName(name)
                            .withSyncLoadWaitingTimeout(remaining / 1_000L).build()));
            response = milvusClient.withTimeout(remainingMillis(deadlineNanos), TimeUnit.MILLISECONDS).search(param);
        }
        require(response);
        var wrapper = new SearchResultsWrapper(response.getData().getResults());
        return wrapper.getIDScore(0).stream().map(hit -> VectorSearchResult.builder()
                .id(hit.getStrID()).score(hit.getScore()).build()).toList();
    }

    private static long remainingMillis(long deadlineNanos) {
        long remaining = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        if (remaining <= 0) throw new IllegalStateException("Business vector search timed out");
        return remaining;
    }

    public void delete(String name, String id) {
        checkId(id);
        if (!exists(name)) return;
        require(milvusClient.delete(DeleteParam.newBuilder().withCollectionName(name)
                .withExpr("id in [\"" + id + "\"]").build()));
    }

    public void dropCollection(String name) {
        if (exists(name)) require(milvusClient.dropCollection(DropCollectionParam.newBuilder()
                .withCollectionName(name).build()));
    }

    private void load(String name) {
        require(milvusClient.loadCollection(LoadCollectionParam.newBuilder().withCollectionName(name).build()));
    }

    private boolean exists(String name) {
        checkName(name);
        var response = milvusClient.hasCollection(HasCollectionParam.newBuilder().withCollectionName(name).build());
        require(response);
        return Objects.requireNonNull(response.getData());
    }

    private static void checkName(String name) {
        if (name == null || !name.matches("biz_[0-9a-f]{32}")) throw new IllegalArgumentException("无效物理集合");
    }

    private static void checkId(String id) {
        if (id == null || !id.matches("[0-9a-f-]{36}")) throw new IllegalArgumentException("无效向量标识");
    }

    private static boolean success(R<?> response) {
        return response != null && response.getException() == null
                && Objects.equals(response.getStatus(), R.Status.Success.getCode());
    }

    private static void require(R<?> response) {
        if (!success(response)) throw new IllegalStateException("Milvus business index operation failed");
    }
}
