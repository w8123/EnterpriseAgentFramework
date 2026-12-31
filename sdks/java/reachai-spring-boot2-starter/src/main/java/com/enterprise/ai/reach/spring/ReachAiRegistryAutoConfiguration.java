package com.enterprise.ai.reach.spring;

import com.enterprise.ai.reach.sdk.graph.ReachAgentGraph;
import com.enterprise.ai.reach.sdk.agent.ReachAgent;
import com.enterprise.ai.reach.sdk.client.ReachAiClient;
import com.enterprise.ai.reach.sdk.client.ReachAiClientConfig;
import com.enterprise.ai.reach.sdk.client.ReachAiResources;
import com.enterprise.ai.reach.sdk.client.ReachWorkflowClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.util.List;
import java.util.stream.Collectors;

@Configuration
@EnableConfigurationProperties(ReachAiRegistryProperties.class)
public class ReachAiRegistryAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(ReachAiRegistryAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    public ReachCapabilityBeanScanner reachCapabilityBeanScanner(ApplicationContext applicationContext,
                                                                 ReachAiRegistryProperties properties) {
        return new ReachCapabilityBeanScanner(applicationContext, properties);
    }

    @Bean
    @ConditionalOnMissingBean
    public ReachAiRegistryTransport reachAiRegistryTransport(ReachAiRegistryProperties properties) {
        ReachAiHttpRegistryTransport transport = new ReachAiHttpRegistryTransport();
        transport.setConnectTimeoutMs(properties.getRegistry().getConnectTimeoutMs());
        transport.setReadTimeoutMs(properties.getRegistry().getReadTimeoutMs());
        return transport;
    }

    @Bean
    @ConditionalOnMissingBean
    public ReachAiRegistryClient reachAiRegistryClient(ReachAiRegistryProperties properties,
                                                       ReachCapabilityBeanScanner capabilityBeanScanner,
                                                       ReachAiRegistryTransport transport,
                                                       ReachCapabilityInvoker invoker) {
        return new ReachAiRegistryClient(properties, capabilityBeanScanner, transport, invoker);
    }

    @Bean
    @ConditionalOnMissingBean
    public ReachAiEmbedTokenClient reachAiEmbedTokenClient(
            ReachAiRegistryProperties properties,
            ReachAiRegistryTransport transport) {
        return new ReachAiEmbedTokenClient(properties, transport);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(ReachAiEmbedPrincipalResolver.class)
    @ConditionalOnClass(name = "org.springframework.web.bind.annotation.RestController")
    public ReachAiEmbedTokenEndpoint reachAiEmbedTokenEndpoint(ReachAiEmbedPrincipalResolver principalResolver,
                                                               ReachAiEmbedTokenClient tokenClient) {
        return new ReachAiEmbedTokenEndpoint(principalResolver, tokenClient);
    }

    @Bean
    @ConditionalOnMissingBean
    public ReachAiAgentGraphClient reachAiAgentGraphClient(
            ReachAiRegistryProperties properties,
            ReachAiRegistryTransport transport) {
        return new ReachAiAgentGraphClient(properties, transport);
    }

    @Bean
    @ConditionalOnMissingBean
    public ReachAiResources reachAiResources(ReachAiRegistryClient registryClient, ReachAiRegistryTransport transport) {
        return new ReachAiResources(() -> buildClientConfig(registryClient.getProperties()),
                (url, headers, bytes) -> transport.exchange("POST", url, headers, bytes));
    }

    @Bean
    @ConditionalOnMissingBean
    public ReachWorkflowClient reachWorkflowClient(ReachAiRegistryClient registryClient, ReachAiRegistryTransport transport) {
        return new ReachWorkflowClient(() -> buildClientConfig(registryClient.getProperties()),
                (method, url, headers, bytes) -> transport.exchange(
                        method, url, headers, "GET".equalsIgnoreCase(method) ? null : bytes),
                null);
    }

    @Bean
    @ConditionalOnMissingBean
    public ReachAiClient reachAiClient(ReachAiRegistryClient registryClient,
                                       ReachAiResources resources,
                                       ReachWorkflowClient workflowClient) {
        return new ReachAiClient(() -> buildClientConfig(registryClient.getProperties()),
                resources, workflowClient);
    }

    static ReachAiClientConfig buildClientConfig(ReachAiRegistryProperties properties) {
        return ReachAiClientConfig.builder()
                .endpoint(properties.getRegistry().getUrl())
                .projectCode(properties.getProject().getCode())
                .appKey(properties.getRegistry().getAppKey())
                .appSecret(properties.getRegistry().getAppSecret())
                .build();
    }

    @Bean
    @ConditionalOnMissingBean
    public ReachAiBusinessIndexClient reachAiBusinessIndexClient(
            ReachAiRegistryProperties properties,
            ReachAiRegistryTransport transport) {
        return new ReachAiBusinessIndexClient(properties, transport);
    }

    @Bean
    @ConditionalOnMissingBean(name = "reachAiRegistryTaskScheduler")
    public TaskScheduler reachAiRegistryTaskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("reachai-registry-heartbeat-");
        scheduler.setDaemon(true);
        return scheduler;
    }

    @Bean
    @ConditionalOnMissingBean
    public ReachAiRegistryHeartbeatScheduler reachAiRegistryHeartbeatScheduler(ReachAiRegistryProperties properties,
                                                                              ReachAiRegistryClient registryClient,
                                                                              @Qualifier("reachAiRegistryTaskScheduler") TaskScheduler taskScheduler,
                                                                              ReachAiDefinitionRegistration definitions) {
        return new ReachAiRegistryHeartbeatScheduler(properties, registryClient, taskScheduler, definitions);
    }

    @Bean
    @ConditionalOnMissingBean
    public ReachCapabilityInvoker reachCapabilityInvoker(ApplicationContext applicationContext) {
        return new ReachCapabilityInvoker(applicationContext);
    }

    @Bean
    @ConditionalOnMissingBean
    public ReachCapabilityInvocationVerifier reachCapabilityInvocationVerifier(ReachAiRegistryProperties properties) {
        return new ReachCapabilityInvocationVerifier(properties);
    }

    @Bean
    @ConditionalOnMissingBean
    public ReachAiRegistryRequestVerifier reachAiRegistryRequestVerifier(ReachAiRegistryProperties properties) {
        return new ReachAiRegistryRequestVerifier(properties);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnClass(name = "org.springframework.web.bind.annotation.RestController")
    public ReachCapabilityEndpoint reachCapabilityEndpoint(ReachCapabilityInvoker invoker,
                                                           ReachCapabilityInvocationVerifier invocationVerifier,
                                                           List<ReachAiSecurityContextBridge> securityContextBridges) {
        return new ReachCapabilityEndpoint(invoker, invocationVerifier, securityContextBridges);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnClass(name = "org.springframework.web.bind.annotation.RestController")
    public ReachCapabilitySyncEndpoint reachCapabilitySyncEndpoint(ReachAiRegistryClient registryClient,
                                                                   ReachAiRegistryRequestVerifier requestVerifier) {
        return new ReachCapabilitySyncEndpoint(registryClient, requestVerifier);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnClass(name = "org.springframework.web.bind.annotation.ControllerAdvice")
    public ReachAiInvocationExceptionHandler reachAiInvocationExceptionHandler() {
        return new ReachAiInvocationExceptionHandler();
    }

    @Bean
    ReachAiDefinitionRegistration reachAiDefinitionRegistration(ReachAiRegistryProperties properties, ReachAiAgentGraphClient client) {
        return new ReachAiDefinitionRegistration(properties, client);
    }

    @Bean
    @ConditionalOnMissingBean(name = "reachAiRegistryStartupRunner")
    public ApplicationRunner reachAiRegistryStartupRunner(ReachAiRegistryProperties properties,
                                                          ReachAiRegistryClient registryClient,
                                                          ReachAiDefinitionRegistration definitions,
                                                          @Qualifier("reachAiRegistryTaskScheduler") TaskScheduler scheduler,
                                                          ObjectProvider<ReachAgentGraph> agentGraphs,
                                                          ObjectProvider<ReachAgent> agentDefinitions) {
        return args -> {
            if (!properties.getRegistry().isEnabled()) return;
            registryClient.registerAndSync();
            List<ReachAgentGraph> graphs = agentGraphs.orderedStream().collect(Collectors.toList());
            List<ReachAgent> agents = agentDefinitions.orderedStream().collect(Collectors.toList());
            // Inventory collection and remote admission can outlast the application's startup budget.
            scheduler.schedule(() -> definitions.start(graphs, agents, registryClient), java.time.Instant.now());
        };
    }

    /** 主动感知: only when {@code reachai.activity.enabled=true} in a Spring MVC application. */
    @Configuration
    @ConditionalOnProperty(prefix = "reachai.activity", name = "enabled", havingValue = "true")
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(name = "org.springframework.web.servlet.config.annotation.WebMvcConfigurer")
    static class ActivityConfiguration {

        @Bean(name = "reachAiActivityTaskScheduler")
        @ConditionalOnMissingBean(name = "reachAiActivityTaskScheduler")
        public TaskScheduler reachAiActivityTaskScheduler() {
            ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
            scheduler.setPoolSize(1);
            scheduler.setThreadNamePrefix("reachai-activity-flush-");
            scheduler.setDaemon(true);
            return scheduler;
        }

        @Bean
        @ConditionalOnMissingBean
        public ReachAiActivityRecorder reachAiActivityRecorder(
                ReachAiRegistryProperties properties,
                ReachAiRegistryTransport transport,
                @Qualifier("reachAiActivityTaskScheduler") TaskScheduler taskScheduler) {
            ReachAiRegistryTransport activityTransport = transport;
            if (transport != null && transport.getClass() == ReachAiHttpRegistryTransport.class) {
                // Isolate activity reporting from the registry transport's 120s read timeout.
                ReachAiHttpRegistryTransport shortTimeout = new ReachAiHttpRegistryTransport();
                shortTimeout.setConnectTimeoutMs(properties.getActivity().getConnectTimeoutMs());
                shortTimeout.setReadTimeoutMs(properties.getActivity().getReadTimeoutMs());
                activityTransport = shortTimeout;
            }
            ReachAiActivityRecorder recorder = new ReachAiActivityRecorder(properties, activityTransport);
            taskScheduler.scheduleWithFixedDelay(() -> {
                try {
                    recorder.flush();
                } catch (Throwable failure) {
                    log.debug("[ReachAI Activity] flush failed: {}", failure.toString());
                }
            }, properties.getActivity().getFlushIntervalMs());
            return recorder;
        }

        @Bean
        @ConditionalOnMissingBean
        public ReachAiActivityInterceptor reachAiActivityInterceptor(
                ReachAiRegistryProperties properties,
                ReachAiActivityRecorder recorder,
                ObjectProvider<ReachAiCurrentUserProvider> currentUsers,
                ObjectProvider<ReachAiEmbedPrincipalResolver> embedPrincipals) {
            return new ReachAiActivityInterceptor(properties, recorder, currentUsers, embedPrincipals);
        }

        @Bean
        @ConditionalOnMissingBean
        public ReachAiActivityResponseAdvice reachAiActivityResponseAdvice(ReachAiRegistryProperties properties,
                                                                           ReachAiActivityRecorder recorder) {
            return new ReachAiActivityResponseAdvice(properties, recorder);
        }

        @Bean
        public ReachAiActivityWebMvcConfigurer reachAiActivityWebMvcConfigurer(ReachAiActivityInterceptor interceptor) {
            return new ReachAiActivityWebMvcConfigurer(interceptor);
        }
    }

    /** Zero-intrusion Spring MVC signed invocation token verification and security context bridge. */
    @Configuration
    @ConditionalOnProperty(prefix = "reachai.capability", name = "bridge-mvc-invocation-token",
            havingValue = "true", matchIfMissing = true)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(name = "org.springframework.web.servlet.config.annotation.WebMvcConfigurer")
    static class MvcInvocationBridgeConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public ReachAiMvcInvocationInterceptor reachAiMvcInvocationInterceptor(
                ReachCapabilityInvocationVerifier invocationVerifier,
                List<ReachAiSecurityContextBridge> securityContextBridges) {
            return new ReachAiMvcInvocationInterceptor(invocationVerifier, securityContextBridges);
        }

        @Bean
        @ConditionalOnMissingBean
        public ReachAiMvcInvocationWebMvcConfigurer reachAiMvcInvocationWebMvcConfigurer(
                ReachAiMvcInvocationInterceptor interceptor) {
            return new ReachAiMvcInvocationWebMvcConfigurer(interceptor);
        }
    }
}
