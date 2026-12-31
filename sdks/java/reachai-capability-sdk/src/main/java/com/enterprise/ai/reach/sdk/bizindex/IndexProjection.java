package com.enterprise.ai.reach.sdk.bizindex;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Cache only explicitly opted-in fields. Never pass an arbitrary DTO to Jackson. */
final class IndexProjection {
    private static final ClassValue<IndexProjection> PROJECTIONS = new ClassValue<IndexProjection>() {
        @Override protected IndexProjection computeValue(Class<?> type) { return new IndexProjection(type); }
    };

    static IndexProjection of(Class<?> type) { return PROJECTIONS.get(type); }

    private final ReachIndex index;
    private final Field id;
    private final Field revision;
    private final Map<String, Field> fields = new LinkedHashMap<>();

    private IndexProjection(Class<?> type) {
        index = type.getAnnotation(ReachIndex.class);
        if (index == null) throw new IllegalArgumentException("@ReachIndex is required");
        Field key = null;
        Field version = null;
        for (Class<?> c = type; c != Object.class && c != null; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                boolean isKey = field.isAnnotationPresent(ReachIndexId.class);
                boolean isVersion = field.isAnnotationPresent(ReachIndexRevision.class);
                ReachIndexField attr = field.getAnnotation(ReachIndexField.class);
                if (!isKey && !isVersion && attr == null) continue;
                if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()
                        || (isKey && (isVersion || key != null)) || (isVersion && version != null)
                        || (attr != null && (isKey || isVersion))) {
                    throw new IllegalArgumentException("Invalid or duplicate index annotation on " + field.getName());
                }
                field.setAccessible(true);
                if (isKey) key = field;
                else if (isVersion) version = field;
                else {
                    String name = attr.name().isEmpty() ? field.getName() : attr.name();
                    if (!name.matches("[A-Za-z][A-Za-z0-9_]{0,63}") || fields.put(name, field) != null) {
                        throw new IllegalArgumentException("Invalid or duplicate index field " + name);
                    }
                }
            }
        }
        if (key == null || version == null || fields.isEmpty()) {
            throw new IllegalArgumentException("Expected @ReachIndexId, @ReachIndexRevision and @ReachIndexField");
        }
        id = key;
        revision = version;
    }

    Map<String, Object> definition() {
        List<Map<String, Object>> schema = new ArrayList<>();
        fields.forEach((name, field) -> {
            ReachIndexField attr = field.getAnnotation(ReachIndexField.class);
            Map<String, Object> column = new LinkedHashMap<>();
            column.put("name", name);
            if (!attr.label().isEmpty()) column.put("label", attr.label());
            column.put("type", attr.type());
            column.put("required", attr.required());
            column.put("semantic", attr.semantic());
            column.put("keyword", attr.keyword());
            column.put("filterable", attr.filterable());
            column.put("weight", attr.weight());
            schema.add(column);
        });
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("indexName", index.name());
        body.put("sourceSystem", index.sourceSystem());
        if (!index.textTemplate().isEmpty()) body.put("textTemplate", index.textTemplate());
        body.put("fieldSchema", Collections.singletonMap("fields", schema));
        return body;
    }

    Map<String, Object> record(Object dto) {
        try {
            Map<String, Object> values = new LinkedHashMap<>();
            for (Map.Entry<String, Field> entry : fields.entrySet()) {
                Object value = entry.getValue().get(dto);
                if (value instanceof LocalDate) value = value.toString();
                if (value != null && !(value instanceof String || value instanceof Number || value instanceof Boolean)) {
                    throw new IllegalArgumentException("Expected scalar index field " + entry.getKey());
                }
                values.put(entry.getKey(), value);
            }
            Object key = id.get(dto);
            Object version = revision.get(dto);
            if (!(key instanceof String || key instanceof Number) || !(version instanceof Integer || version instanceof Long)) {
                throw new IllegalArgumentException("Expected string or numeric ID and integer revision");
            }
            return ReachBusinessIndex.record(key.toString(), ((Number) version).longValue(), values);
        } catch (IllegalAccessException e) {
            throw new IllegalArgumentException("Cannot read annotated index record", e);
        }
    }
}
