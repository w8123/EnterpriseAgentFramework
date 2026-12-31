package com.enterprise.ai.runtime.supervisor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** This deployment can operate exclusively with server-granted external engines. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "eaf.agent.agentscope.enabled", havingValue = "false")
@Import(SupervisorPlatform.class)
class PlatformEngineConfiguration {}
