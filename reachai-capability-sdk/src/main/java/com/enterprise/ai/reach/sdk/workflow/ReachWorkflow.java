package com.enterprise.ai.reach.sdk.workflow;

import com.enterprise.ai.reach.sdk.annotation.ReachCapability;
import com.enterprise.ai.reach.sdk.annotation.ReachParam;
import com.enterprise.ai.reach.sdk.graph.ReachAgentGraph;
import com.enterprise.ai.reach.sdk.graph.ReachGraph;
import com.enterprise.ai.reach.sdk.graph.ReachGraphSpec;
import com.enterprise.ai.reach.sdk.graph.ReachGraphSerializer;
import com.fasterxml.jackson.annotation.JsonIgnore;

import java.io.Serializable;
import java.lang.invoke.MethodType;
import java.lang.invoke.SerializedLambda;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;

/** A typed, code-owned Workflow. A Starter registers this definition when declared as a Bean. */
public final class ReachWorkflow<I, O> extends ReachAgentGraph {
    private final Class<I> inputType;
    private final String inputName;
    private final Class<O> outputType;
    private final Map<String, Object> outputSchema;
    private final Long sourceRevision;
    private final List<MethodStep> methodSteps;
    private final String methodGraph;

    private ReachWorkflow(ReachAgentGraph graph, Class<I> inputType, String inputName, Class<O> outputType, Long sourceRevision,
                          List<MethodStep> steps, boolean directMethodChain) {
        super(graph.getCode(), graph.getName(), graph.getDescription(), graph.getExecutionEngine(),
                graph.getModelInstanceId(), graph.getSystemPrompt(), graph.getVisibility(),
                graph.getGraphSpec(), graph.getMetadata());
        this.inputType = inputType;
        this.inputName = inputName;
        this.outputType = outputType;
        this.outputSchema = WorkflowSchemas.describe(outputType, false);
        this.sourceRevision = sourceRevision;
        this.methodSteps = Collections.unmodifiableList(new ArrayList<MethodStep>(steps));
        this.methodGraph = directMethodChain ? ReachGraphSerializer.toJson(graph.getGraphSpec()) : null;
    }

    public static <I, O> Builder<I, O> define(String code, Class<I> inputType, Class<O> outputType) {
        return new Builder<I, O>(code, inputType, outputType);
    }

    @JsonIgnore public Class<I> getInputType() { return inputType; }
    /** MCP accepts object arguments. Scalar and collection inputs occupy one named field. */
    @JsonIgnore public boolean isInputWrapped() {
        return inputName != null;
    }
    /** The public field for a wrapped input, or null for a DTO passed as the root object. */
    @JsonIgnore public String getInputName() { return inputName; }
    @JsonIgnore public Class<O> getOutputType() { return outputType; }
    public Map<String, Object> getOutputSchema() { return outputSchema; }
    public Long getSourceRevision() { return sourceRevision; }

    /** Host-only callbacks for the JDK 17 embedded runner. They never enter the registration payload. */
    @JsonIgnore
    public List<MethodStep> getMethodSteps() {
        if (methodSteps.isEmpty() || methodGraph == null || !methodGraph.equals(ReachGraphSerializer.toJson(getGraphSpec()))) {
            throw new IllegalStateException("Embedded execution requires an unmodified chain of direct Java method steps");
        }
        return methodSteps;
    }

    public static final class MethodStep {
        private final String id;
        private final Method method;
        private final BusinessMethod<Object, ?> invocation;

        private <A, B> MethodStep(String id, Method method, BusinessMethod<A, B> reference) {
            this.id = id;
            this.method = method;
            // Builder.step has already verified the argument and return types of the chain.
            @SuppressWarnings("unchecked") BusinessMethod<Object, ?> callable = (BusinessMethod<Object, ?>) reference;
            this.invocation = callable;
        }

        public String getId() { return id; }
        public Method getMethod() { return method; }
        public Object invoke(Object argument) throws Exception { return invocation.apply(argument); }
    }

    /** A reference such as refunds::quote. The SDK inspects the declaration without calling the bean. */
    @FunctionalInterface
    public interface BusinessMethod<A, B> extends Serializable {
        B apply(A input) throws Exception;
    }

    public static final class Builder<I, O> {
        private final ReachGraph.Builder graph;
        private final Class<I> inputType;
        private final Class<O> outputType;
        private final Map<String, Object> inputSchema;
        private String inputName;
        private final Map<String, MethodStep> steps = new LinkedHashMap<String, MethodStep>();
        private boolean directMethodChain = true;
        private Class<?> previousType;
        private String previousId;
        private Long revision = 1L;
        private ReachGraphSpec nativeGraph;

        private Builder(String code, Class<I> inputType, Class<O> outputType) {
            this.graph = ReachGraph.workflow(code);
            this.inputType = Objects.requireNonNull(inputType, "inputType");
            this.outputType = Objects.requireNonNull(outputType, "outputType");
            this.previousType = inputType;
            this.inputSchema = WorkflowSchemas.describe(inputType, true);
        }

        public Builder<I, O> name(String name) { graph.name(name); return this; }
        public Builder<I, O> description(String description) { graph.description(description); return this; }

        /** Give the single scalar or collection argument a public field name. Defaults to "value". */
        public Builder<I, O> inputName(String name) {
            if ("object".equals(inputSchema.get("type"))) {
                throw new IllegalArgumentException("Object inputs already expose their own fields");
            }
            if (name == null || !name.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                throw new IllegalArgumentException("inputName must be a single field identifier");
            }
            inputName = name;
            return this;
        }

        /** Supply a complete cloud GraphSpec, including its branches, loops, edges and entry/exit nodes. */
        public Builder<I, O> graph(ReachGraphSpec spec) {
            if (previousId != null || nativeGraph != null) throw new IllegalStateException("Workflow already has a graph");
            nativeGraph = ReachGraphSerializer.copyOf(Objects.requireNonNull(spec, "graphSpec"));
            directMethodChain = false;
            return this;
        }

        /** A monotonically increasing release number prevents older replicas from replacing this draft. */
        public Builder<I, O> revision(long number) {
            if (number <= 0) throw new IllegalArgumentException("source revision must be positive");
            revision = number;
            return this;
        }

        /** Steps execute in declaration order and pass the previous structured result to the next method. */
        public <A, B> Builder<I, O> step(String id, BusinessMethod<A, B> reference) {
            requireLinearGraph();
            Method method = declaration(reference);
            ReachCapability capability = method.getAnnotation(ReachCapability.class);
            if (capability == null || method.getParameterCount() != 1 || method.getReturnType() == Void.TYPE) {
                throw new IllegalArgumentException("step requires an @ReachCapability method with one input and a return value");
            }
            Parameter parameter = method.getParameters()[0];
            if (previousType == null || !box(parameter.getType()).isAssignableFrom(box(previousType))) {
                throw new IllegalArgumentException("step input type does not match the previous output: " + id);
            }
            String methodCode = capability.name().trim().isEmpty() ? method.getName() : capability.name().trim();
            graph.projectMethod(id, methodCode, capability.implementationRevision());
            if (previousId != null) graph.input(argumentName(parameter), "nodeOutput." + previousId);
            if (!capability.title().trim().isEmpty()) graph.nodeName(capability.title());
            graph.nodeDescription(capability.description());
            link(id);
            previousType = method.getReturnType();
            steps.put(id.trim(), new MethodStep(id.trim(), method, reference));
            return this;
        }

        /** For methods with several arguments, supply the accepted qualified name and map inputs explicitly. */
        public Builder<I, O> capability(String id, String qualifiedName) {
            requireLinearGraph();
            directMethodChain = false;
            graph.capability(id).qualifiedName(qualifiedName);
            link(id);
            previousType = null;
            return this;
        }

        public Builder<I, O> input(String argument, String expression) {
            requireLinearGraph();
            directMethodChain = false;
            graph.input(argument, expression);
            return this;
        }

        public Builder<I, O> model(String id, String modelInstanceId, String promptTemplate) {
            requireLinearGraph();
            graph.llm(id, modelInstanceId, promptTemplate);
            link(id);
            directMethodChain = false;
            previousType = String.class;
            return this;
        }

        public Builder<I, O> retrieve(String id, String knowledgeBaseCode, String queryExpression) {
            requireLinearGraph();
            graph.retrieve(id, knowledgeBaseCode, queryExpression);
            link(id);
            directMethodChain = false;
            previousType = null;
            return this;
        }

        private void requireLinearGraph() {
            if (nativeGraph != null) throw new IllegalStateException("Cannot append steps to a complete GraphSpec");
        }

        private void link(String id) {
            if (previousId != null) graph.edge(previousId, id);
            previousId = id.trim();
        }

        public ReachWorkflow<I, O> build() {
            if (previousType != null && previousId != null && !box(outputType).isAssignableFrom(box(previousType))) {
                throw new IllegalArgumentException("final step does not return the declared workflow output type");
            }
            ReachAgentGraph definition = nativeGraph == null ? graph.build() : graph.definition(ReachGraphSerializer.copyOf(nativeGraph));
            ReachGraphSpec spec = definition.getGraphSpec();
            String wrapper = "object".equals(inputSchema.get("type")) ? null : (inputName == null ? "value" : inputName);
            String entryExpression = wrapper == null ? "params" : "params." + wrapper;
            ReachParam wrappedInput = null;
            for (ReachGraphSpec.Node node : spec.getNodes()) {
                MethodStep step = steps.get(node.getId());
                if (step != null) {
                    Method method = step.getMethod();
                    Parameter parameter = method.getParameters()[0];
                    ReachParam annotation = parameter.getAnnotation(ReachParam.class);
                    String argument = argumentName(parameter);
                    node.setInputSchema(argumentSchema(argument, WorkflowSchemas.describe(parameter.getType(), true), annotation));
                    node.setOutputSchema(WorkflowSchemas.describe(method.getReturnType(), false));
                    if (node.getId().equals(spec.getEntryNodeId()) && bindEntryArgument(node, argument, entryExpression)) {
                        wrappedInput = annotation;
                    }
                }
            }
            if (spec.getInputSchema() == null) {
                spec.setInputSchema(wrapper == null ? inputSchema : argumentSchema(wrapper, inputSchema, wrappedInput));
            } else if (inputName != null) {
                Object fields = spec.getInputSchema().get("properties");
                if (!(fields instanceof Map) || !((Map<?, ?>) fields).containsKey(inputName)) {
                    throw new IllegalArgumentException("GraphSpec inputSchema must declare the requested inputName: " + inputName);
                }
            }
            return new ReachWorkflow<I, O>(definition, inputType, wrapper, outputType, revision,
                    new ArrayList<MethodStep>(steps.values()), directMethodChain);
        }

        @SuppressWarnings("unchecked")
        private boolean bindEntryArgument(ReachGraphSpec.Node node, String argument, String expression) {
            if (node.getConfig() == null) node.setConfig(new LinkedHashMap<String, Object>());
            Map<String, Object> mappings = new LinkedHashMap<String, Object>();
            mappings.put(argument, expression);
            Map<String, Object> explicit = (Map<String, Object>) node.getConfig().put("inputMapping", mappings);
            if (explicit != null) mappings.putAll(explicit);
            return expression.equals(mappings.get(argument));
        }
    }

    private static String argumentName(Parameter parameter) {
        ReachParam annotation = parameter.getAnnotation(ReachParam.class);
        if (annotation != null && !annotation.name().trim().isEmpty()) return annotation.name().trim();
        return parameter.isNamePresent() ? parameter.getName() : "arg0";
    }

    private static Map<String, Object> argumentSchema(String name, Map<String, Object> value, ReachParam annotation) {
        Map<String, Object> property = new LinkedHashMap<String, Object>(value);
        Map<String, Object> schema = new LinkedHashMap<String, Object>();
        schema.put("type", "object");
        schema.put("properties", Collections.singletonMap(name, property));
        if (annotation != null) {
            String description = annotation.description().trim();
            if (!description.isEmpty()) property.put("description", description);
            if (annotation.required()) schema.put("required", Collections.singletonList(name));
        }
        return schema;
    }

    private static Method declaration(Serializable reference) {
        Objects.requireNonNull(reference, "business method reference");
        try {
            Method replacement = reference.getClass().getDeclaredMethod("writeReplace");
            replacement.setAccessible(true);
            SerializedLambda lambda = (SerializedLambda) replacement.invoke(reference);
            ClassLoader loader = reference.getClass().getClassLoader();
            Class<?> owner = Class.forName(lambda.getImplClass().replace('/', '.'), false, loader);
            MethodType signature = MethodType.fromMethodDescriptorString(lambda.getImplMethodSignature(), loader);
            return resolveAnnotatedMethod(owner, lambda.getImplMethodName(), signature.parameterArray());
        } catch (ReflectiveOperationException | ClassCastException error) {
            throw new IllegalArgumentException("Expected a direct reference to an @ReachCapability method", error);
        }
    }

    /**
     * Resolves the declared method even when the captured target bean is wrapped by a Spring CGLIB or JDK proxy.
     */
    private static Method resolveAnnotatedMethod(Class<?> owner, String methodName, Class<?>[] parameterTypes)
            throws NoSuchMethodException {
        Method fallback = null;
        for (Class<?> cursor = owner; cursor != null && cursor != Object.class; cursor = cursor.getSuperclass()) {
            try {
                Method candidate = cursor.getDeclaredMethod(methodName, parameterTypes);
                if (candidate.getAnnotation(ReachCapability.class) != null) {
                    return candidate;
                }
                if (fallback == null) {
                    fallback = candidate;
                }
            } catch (NoSuchMethodException ignored) {
                // Continue walking superclass hierarchy (e.g. CGLIB proxy -> target class).
            }
        }
        Method ifaceMethod = findAnnotatedOnInterfaces(owner, methodName, parameterTypes);
        if (ifaceMethod != null) {
            return ifaceMethod;
        }
        if (fallback != null) {
            return fallback;
        }
        return owner.getDeclaredMethod(methodName, parameterTypes);
    }

    private static Method findAnnotatedOnInterfaces(Class<?> type, String methodName, Class<?>[] parameterTypes) {
        for (Class<?> cursor = type; cursor != null && cursor != Object.class; cursor = cursor.getSuperclass()) {
            for (Class<?> iface : cursor.getInterfaces()) {
                try {
                    Method candidate = iface.getMethod(methodName, parameterTypes);
                    if (candidate.getAnnotation(ReachCapability.class) != null) {
                        return candidate;
                    }
                } catch (NoSuchMethodException ignored) {
                    // Try next interface.
                }
            }
        }
        return null;
    }

    private static Class<?> box(Class<?> type) {
        return type.isPrimitive() ? MethodType.methodType(type).wrap().returnType() : type;
    }
}
