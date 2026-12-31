<template>
  <WorkbenchPage class="personal-memory-page" layout="list">
    <PageHeader
      v-if="!isMobile"
      variant="standard"
      presentation="plain"
      action-presentation="inline"
      domain="agent"
      title="我的记忆"
    >
      <template #meta><MemoryStatus :state="workspace?.controls" /></template>
      <template #actions>
        <LiquidGlassButton source="wallpaper" :icon="Setting" @click="workspace?.controls?.openSettings()">记忆设置</LiquidGlassButton>
        <LiquidGlassButton v-if="workspace?.canCreate" source="wallpaper" type="primary" :icon="Plus" @click="workspace.openCreate()">新增记忆</LiquidGlassButton>
      </template>
    </PageHeader>

    <MemoryWorkspace ref="workspace" class="workbench-list-surface" :api="myMemoryApi" source="wallpaper" />
  </WorkbenchPage>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { Setting, Plus } from '@element-plus/icons-vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import MemoryStatus from '@/components/memory/MemoryStatus.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import WorkbenchPage from '@/components/common/WorkbenchPage.vue'
import MemoryWorkspace from '@/components/memory/MemoryWorkspace.vue'
import { myMemoryApi } from '@/api/memory'
import { useMobileShell } from '@/utils/mobileShell'

const isMobile = useMobileShell()
const workspace = ref<InstanceType<typeof MemoryWorkspace>>()
</script>
