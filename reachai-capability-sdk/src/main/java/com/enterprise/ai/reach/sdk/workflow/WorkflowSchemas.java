package com.enterprise.ai.reach.sdk.workflow;

import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.introspect.BeanPropertyDefinition;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Describes Jackson wire properties without constructing or invoking business objects. */
public final class WorkflowSchemas {
    private static final ObjectMapper JSON = new ObjectMapper();

    private WorkflowSchemas() { }

    public static Map<String, Object> describe(Class<?> type, boolean input) {
        return describe(JSON.constructType(type), input, new HashSet<Class<?>>());
    }

    private static Map<String, Object> describe(JavaType type, boolean input, Set<Class<?>> parents) {
        Map<String, Object> schema = new LinkedHashMap<String, Object>();
        if (type == null || type.hasRawClass(Object.class)) return schema;
        Class<?> raw = type.getRawClass();
        String jsonType;
        if (raw == Void.TYPE || raw == Void.class) jsonType = "null";
        else if (raw == Boolean.TYPE || raw == Boolean.class) jsonType = "boolean";
        else if (raw == Byte.TYPE || raw == Byte.class || raw == Short.TYPE || raw == Short.class
                || raw == Integer.TYPE || raw == Integer.class || raw == Long.TYPE || raw == Long.class
                || raw == java.math.BigInteger.class) jsonType = "integer";
        else if (Number.class.isAssignableFrom(raw) || raw == Float.TYPE || raw == Double.TYPE) jsonType = "number";
        else if (raw == Character.class || raw == Character.TYPE || CharSequence.class.isAssignableFrom(raw)
                || raw.isEnum() || raw == java.util.UUID.class) jsonType = "string";
        else if (type.isArrayType() || type.isCollectionLikeType()) jsonType = "array";
        else jsonType = "object";
        schema.put("type", jsonType);
        // A reference-valued Java result, including a DTO field, can legitimately be null.
        if (!input && !raw.isPrimitive() && !"null".equals(jsonType)) schema.put("nullable", true);
        if (!parents.add(raw)) return schema;
        try {
            if ("array".equals(jsonType)) {
                schema.put("items", describe(type.getContentType(), input, parents));
            } else if (type.isMapLikeType()) {
                schema.put("additionalProperties", describe(type.getContentType(), input, parents));
            } else if ("object".equals(jsonType)) {
                BeanDescription bean = input ? JSON.getDeserializationConfig().introspect(type)
                        : JSON.getSerializationConfig().introspect(type);
                Map<String, Object> properties = new LinkedHashMap<String, Object>();
                List<String> required = new ArrayList<String>();
                for (BeanPropertyDefinition property : bean.findProperties()) {
                    if (input ? !property.couldDeserialize() : !property.couldSerialize()) continue;
                    properties.put(property.getName(), describe(property.getPrimaryType(), input, parents));
                    if (property.isRequired()) required.add(property.getName());
                }
                schema.put("properties", properties);
                if (!required.isEmpty()) schema.put("required", required);
            }
            return schema;
        } finally {
            parents.remove(raw);
        }
    }
}
