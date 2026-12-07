package com.enterprise.ai.reach.spring;

import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Many business systems answer HTTP 200 with {@code {"code": 1002, "msg": "客户名称不能为空"}}. This advice reads the
 * already-built response object (no serialization, no change to the body) and marks such answers as failures.
 */
@ControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
public class ReachAiActivityResponseAdvice implements ResponseBodyAdvice<Object> {

    static final String BUSINESS_ERROR = ReachAiActivityResponseAdvice.class.getName() + ".BUSINESS_ERROR";
    private static final int MAX_ACCESSOR_CACHE = 2048;
    private static final ConcurrentHashMap<Class<?>, EnvelopeAccessors> ACCESSOR_CACHE =
            new ConcurrentHashMap<Class<?>, EnvelopeAccessors>();

    private final List<Integer> successCodes;
    private final ReachAiActivityRecorder recorder;

    public ReachAiActivityResponseAdvice(ReachAiRegistryProperties properties) {
        this(properties, null);
    }

    public ReachAiActivityResponseAdvice(ReachAiRegistryProperties properties, ReachAiActivityRecorder recorder) {
        this.successCodes = properties.getActivity().getSuccessCodes();
        this.recorder = recorder;
    }

    @Override
    public boolean supports(MethodParameter returnType, Class converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType selectedContentType,
                                  Class selectedConverterType, ServerHttpRequest request, ServerHttpResponse response) {
        if (recorder != null && recorder.isPaused()) {
            return body;
        }
        try {
            RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
            if (attributes != null && attributes.getAttribute(ReachAiActivityInterceptor.START,
                    RequestAttributes.SCOPE_REQUEST) != null) {
                String failure = businessFailure(body, successCodes);
                if (failure != null) attributes.setAttribute(BUSINESS_ERROR, failure, RequestAttributes.SCOPE_REQUEST);
            }
        } catch (Throwable ignored) {
            // recording must never change what the business system answers
        }
        return body;
    }

    static String businessFailure(Object body, List<Integer> successCodes) {
        if (body == null || body instanceof CharSequence || body instanceof byte[]
                || body instanceof Iterable || body.getClass().isArray()
                || body.getClass().getName().startsWith("org.springframework.core.io.")) {
            return null;
        }
        Object code;
        Object success;
        Object message;
        boolean hasEnvelopeMarker;
        if (body instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) body;
            code = map.get("code");
            success = map.get("success");
            message = map.containsKey("msg") ? map.get("msg") : map.get("message");
            hasEnvelopeMarker = map.containsKey("msg") || map.containsKey("message") || map.containsKey("data")
                    || map.containsKey("success") || map.containsKey("error") || map.size() == 1;
        } else {
            EnvelopeAccessors accessors = accessorsFor(body.getClass());
            if (!accessors.hasEnvelopeMarker) {
                return null;
            }
            code = invoke(body, accessors.getCode);
            success = invoke(body, accessors.getSuccess);
            message = invoke(body, accessors.getMsg);
            if (message == null) message = invoke(body, accessors.getMessage);
            hasEnvelopeMarker = true;
        }
        boolean failed = false;
        if (Boolean.FALSE.equals(success)) failed = true;
        Integer numeric = hasEnvelopeMarker ? number(code) : null;
        if (numeric != null && !successCodes.contains(numeric)) failed = true;
        if (!failed) return null;
        if (message instanceof String && !((String) message).trim().isEmpty()) return ((String) message).trim();
        return numeric == null ? "业务处理失败" : "业务返回码 " + numeric;
    }

    private static EnvelopeAccessors accessorsFor(Class<?> type) {
        EnvelopeAccessors cached = ACCESSOR_CACHE.get(type);
        if (cached != null) return cached;
        EnvelopeAccessors resolved = EnvelopeAccessors.inspect(type);
        if (ACCESSOR_CACHE.size() < MAX_ACCESSOR_CACHE) {
            ACCESSOR_CACHE.putIfAbsent(type, resolved);
        }
        return resolved;
    }

    private static Object invoke(Object target, Method method) {
        if (method == null) return null;
        try {
            return method.invoke(target);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Integer number(Object code) {
        if (code instanceof Number) return ((Number) code).intValue();
        if (code instanceof String && ((String) code).trim().matches("-?\\d{1,9}")) {
            return Integer.valueOf(((String) code).trim());
        }
        return null;
    }

    private static final class EnvelopeAccessors {
        final Method getCode;
        final Method getSuccess;
        final Method getMsg;
        final Method getMessage;
        final boolean hasEnvelopeMarker;

        EnvelopeAccessors(Method getCode, Method getSuccess, Method getMsg, Method getMessage, boolean hasEnvelopeMarker) {
            this.getCode = getCode;
            this.getSuccess = getSuccess;
            this.getMsg = getMsg;
            this.getMessage = getMessage;
            this.hasEnvelopeMarker = hasEnvelopeMarker;
        }

        static EnvelopeAccessors inspect(Class<?> type) {
            Method getCode = null;
            Method getSuccess = null;
            Method isSuccess = null;
            Method getMsg = null;
            Method getMessage = null;
            boolean hasDataOrError = false;
            for (Method method : type.getMethods()) {
                if (method.getParameterCount() != 0) continue;
                String name = method.getName();
                if ("getCode".equals(name)) getCode = method;
                else if ("getSuccess".equals(name)) getSuccess = method;
                else if ("isSuccess".equals(name)) isSuccess = method;
                else if ("getMsg".equals(name)) getMsg = method;
                else if ("getMessage".equals(name)) getMessage = method;
                else if ("getData".equals(name) || "getError".equals(name)) hasDataOrError = true;
            }
            Method success = getSuccess != null ? getSuccess : isSuccess;
            boolean marker = success != null || getMsg != null || getMessage != null || hasDataOrError;
            return new EnvelopeAccessors(getCode, success, getMsg, getMessage, marker);
        }
    }
}
