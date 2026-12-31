<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { Connection, List, Promotion, QuestionFilled, Setting } from '@element-plus/icons-vue'
import PageHeader from '@/components/common/PageHeader.vue'
import WorkbenchPage from '@/components/common/WorkbenchPage.vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassNav, LiquidGlassNotice } from '@/components/common/liquid-glass'
import { getA2aHubStatus } from '@/api/a2aHub'

const route = useRoute()
const helpVisible = ref(false)
const protocolEnabled = ref<boolean | null>(null)
const items = [
  { path: '/a2a-hub/publications', label: '对外服务', hint: '让外部 Agent 调用本平台 Agent', icon: Promotion },
  { path: '/a2a-hub/remote-agents', label: '外部 Agent', hint: '接入可协作的外部 Agent', icon: Connection },
  { path: '/a2a-hub/tasks', label: '协作任务', hint: '查看双向协作任务与执行记录', icon: List },
  { path: '/a2a-hub/trust', label: '信任与策略', hint: '配置访问策略、调用身份与密钥', icon: Setting },
]

const activePath = computed(() => items.find((item) => route.path.startsWith(item.path))?.path ?? '/a2a-hub/publications')

onMounted(async () => {
  try {
    const { data } = await getA2aHubStatus()
    protocolEnabled.value = Boolean(data?.protocolEnabled)
  } catch {
    protocolEnabled.value = null
  }
})
</script>

<template>
  <WorkbenchPage class="a2a-hub-layout" layout="list">
    <PageHeader
      variant="overview"
      height-preset="compact"
      presentation="plain"
      action-presentation="inline"
      domain="platform"
      title="A2A 互联中心"
    >
      <template #actions>
        <div class="hub-navigation">
          <LiquidGlassNav source="wallpaper" class="hub-nav" aria-label="A2A 互联中心工作区">
            <router-link
              v-for="item in items"
              :key="item.path"
              :to="item.path"
              :class="{ 'is-active': activePath === item.path }"
              :aria-current="activePath === item.path ? 'page' : undefined"
              :title="item.hint"
            >
              <el-icon v-if="item.icon" aria-hidden="true"><component :is="item.icon" /></el-icon>
              {{ item.label }}
            </router-link>
          </LiquidGlassNav>
          <LiquidGlassButton source="wallpaper" :icon="QuestionFilled" aria-label="A2A 使用说明" @click="helpVisible = true">
            使用说明
          </LiquidGlassButton>
        </div>
      </template>
    </PageHeader>

    <LiquidGlassNotice
      v-if="protocolEnabled === false"
      type="warning"
      title="当前环境尚未开启 A2A 公共协议网关（reachai.a2a-hub.enabled=false）；管理配置可预先准备，启用服务开关后外部调用方可正式连通。"
      source="backdrop"
    />

    <router-view v-slot="{ Component }">
      <component :is="Component" class="glass-loading-surface" />
    </router-view>

    <AppDialog v-model="helpVisible" title="A2A 使用说明" width="min(600px, 94vw)">
      <div class="hub-help">
        <h3>对外服务</h3>
        <p>选择本平台 Agent 的已发布配置版本创建对外服务修订，检查通过后确认发布；后续 Agent 更新配置时可在详情抽屉一键基于最新配置新建修订，并复制接入地址与调用示例。</p>
        <h3>外部 Agent</h3>
        <p>通过 HTTPS Agent Card 地址接入外部 Agent，完成验证与审核后，即可在本地 Agent 的协作配置中绑定并委派任务。</p>
        <h3>协作任务</h3>
        <p>「对外服务」表示外部调用本平台，「外部协作」表示本平台调用外部。按方向和状态筛选任务，打开详情可查看调用身份、运行记录与输出产物。</p>
        <h3>信任与策略</h3>
        <p>信任策略控制调用范围、数据保留期与并发限额；对外服务入站 API Key 仅在签发或轮换时显示一次，外部协作密钥加密保存后不可回显。</p>
      </div>
    </AppDialog>
  </WorkbenchPage>
</template>

<style scoped lang="scss">
.a2a-hub-layout {
  width: min(100%, 1840px);
  margin-inline: auto;
  gap: var(--layout-page-gap);
}

.hub-navigation {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--layout-control-gap);
  min-width: 0;
}

.hub-nav { margin-top: 0; }
.hub-help { color: var(--text-secondary); line-height: 1.7; }
.hub-help h3 { margin: 16px 0 4px; color: var(--text-primary); font-size: 14px; }
.hub-help h3:first-child { margin-top: 0; }
.hub-help p { margin: 0; }
</style>
