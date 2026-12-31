package com.enterprise.ai.model.catalog;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.ai.model.instance.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CompletableFuture;

/** Follow the existing opt-in switch. No inference requests, no automatic writes to instances. */
@Component
@RequiredArgsConstructor
@Slf4j
public class ProviderCapabilityRefresh {
    private final ModelCatalogSettingsService settings;
    private final ModelInstanceMapper instances;
    private final ModelDiscoveryService discovery;
    private final AtomicBoolean running = new AtomicBoolean();

    @Scheduled(initialDelayString = "${model.catalog-sync.initial-delay-ms:600000}", fixedDelay = 86400000)
    public void refresh() {
        if (!settings.autoSyncEnabled() || !running.compareAndSet(false,true)) return;
        CompletableFuture.runAsync(this::refreshAccounts).whenComplete((ignored,error) -> {
            running.set(false);
            if (error != null) log.warn("Could not refresh provider model capabilities");
        });
    }

    void refreshAccounts() {
        var visited = new HashSet<String>();
        for (var instance : instances.selectList(new LambdaQueryWrapper<ModelInstanceEntity>()
                .select(ModelInstanceEntity::getId,ModelInstanceEntity::getProviderAccountId)
                .eq(ModelInstanceEntity::getStatus,"ACTIVE").eq(ModelInstanceEntity::getModelType,"LLM"))) {
            if (instance.getProviderAccountId() != null && !visited.add(instance.getProviderAccountId())) continue;
            if (!settings.autoSyncEnabled() || Thread.currentThread().isInterrupted()) return;
            try {
                discovery.refresh(instance.getId());
            } catch (RuntimeException ex) {
                log.warn("Provider capability refresh unavailable for model instance {}", instance.getId());
            }
        }
    }
}
