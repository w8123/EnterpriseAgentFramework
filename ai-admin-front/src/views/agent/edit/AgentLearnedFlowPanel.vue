<template>
  <div v-if="loading && !candidates.length" class="flow-empty" role="status">正在加载沉淀建议…</div>
  <div v-else-if="failed" class="flow-empty" role="alert">
    未能加载沉淀建议
    <el-button @click="load">重试</el-button>
  </div>
  <div v-else-if="!candidates.length" class="flow-empty">
    <el-icon><Opportunity /></el-icon>
    <strong>暂无沉淀建议</strong>
    <span>有新的建议时，会在这里显示。</span>
  </div>
  <section v-else class="learned-flow-panel">
    <header class="learned-flow-panel__header">
      <p v-if="readonly">请在有编辑权限、已保存修改并结束调试执行后操作。</p>
      <strong>可以沉淀为直达流程的请求</strong>
      <p>
        下面这些请求，助手近 30 天多次靠推理完成。沉淀为直达流程后，再遇到同类请求会直接执行，更快也更省 token。
        生成的草稿不会对员工生效，确认启用后才会用到。
      </p>
    </header>
    <ul class="learned-flow-panel__list">
      <li v-for="item in candidates" :key="item.sourceRef" class="learned-flow-panel__item">
        <div class="learned-flow-panel__copy">
          <strong>{{ item.title }}</strong>
          <small>推理完成 {{ item.runCount }} 次，平均 {{ formatLatency(item.avgLatencyMs) }}</small>
        </div>
        <div class="learned-flow-panel__actions">
          <span v-if="item.attached" class="asset-pill is-success">已启用</span>
          <template v-else-if="item.workflowId">
            <el-button link type="primary" @click="openStudio(item.workflowId)">查看草稿</el-button>
            <el-button
              v-if="canPublish"
              type="primary"
              :disabled="readonly || !!busy" :loading="busy === item.sourceRef"
              @click="enable(item)"
            >
              确认启用
            </el-button>
          </template>
          <el-button v-else :disabled="readonly || !!busy" :loading="busy === item.sourceRef" @click="draft(item)">生成流程草稿</el-button>
        </div>
      </li>
    </ul>
  </section>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Opportunity } from '@element-plus/icons-vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { platformSessionUser } from '@/auth/platformSession'
import {
  hasPlatformPermission,
  PLATFORM_PERMISSION_AGENT_PUBLISH,
  PLATFORM_PERMISSION_WORKFLOW_PUBLISH,
} from '@/auth/platformAccess'
import {
  draftLearnedFlow,
  enableLearnedFlow,
  listLearnedFlows,
  type LearnedFlowCandidate,
} from '@/api/agentLearnedFlow'

const props = defineProps<{ agentId: string; readonly?: boolean }>()
const emit = defineEmits<{ (event: 'enabled'): void }>()

const router = useRouter()
const candidates = ref<LearnedFlowCandidate[]>([])
const busy = ref('')
const loading = ref(true)
const failed = ref(false)
let loadReqSeq = 0
const canPublish = computed(() => {
  const perms = platformSessionUser.value?.permissions
  return hasPlatformPermission(perms, PLATFORM_PERMISSION_AGENT_PUBLISH)
    && hasPlatformPermission(perms, PLATFORM_PERMISSION_WORKFLOW_PUBLISH)
})

function formatLatency(ms: number) {
  const safe = Math.max(0, Number(ms) || 0)
  if (safe < 1000) return `${Math.max(1, Math.round(safe))} ms`
  return `${(safe / 1000).toFixed(1)} 秒`
}

async function load() {
  const targetAgentId = props.agentId
  if (!targetAgentId) {
    loadReqSeq += 1
    candidates.value = []
    return
  }
  loading.value = true
  failed.value = false
  const seq = ++loadReqSeq
  try {
    const { data } = await listLearnedFlows(targetAgentId)
    if (seq !== loadReqSeq || props.agentId !== targetAgentId) return
    candidates.value = Array.isArray(data) ? data : []
  } catch {
    if (seq !== loadReqSeq || props.agentId !== targetAgentId) return
    failed.value = true
    candidates.value = []
  } finally {
    if (seq === loadReqSeq) loading.value = false
  }
}

async function draft(item: LearnedFlowCandidate) {
  if (props.readonly || busy.value) return
  busy.value = item.sourceRef
  try {
    await draftLearnedFlow(props.agentId, item.sourceRef)
    ElMessage.success('已生成流程草稿，确认启用后才会对员工生效')
    await load()
  } finally {
    busy.value = ''
  }
}

async function enable(item: LearnedFlowCandidate) {
  try {
    await ElMessageBox.confirm(
      `启用后会发布流程「${item.title}」并发布助手的新版本，员工再问同类问题时直接走这个流程。`,
      '确认启用直达流程',
      { confirmButtonText: '确认启用', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  if (props.readonly || busy.value) return
  busy.value = item.sourceRef
  try {
    await enableLearnedFlow(props.agentId, item.sourceRef)
    ElMessage.success('已启用')
    await load()
    emit('enabled')
  } finally {
    busy.value = ''
  }
}

function openStudio(workflowId?: string | null) {
  if (!workflowId) return
  const target = router.resolve(`/workflows/${workflowId}/studio`)
  window.open(target.href, '_blank', 'noopener')
}

onMounted(load)
onBeforeUnmount(() => {
  loadReqSeq += 1
})
watch(() => props.agentId, (next, prev) => {
  if (next !== prev) {
    candidates.value = []
    if (next) void load()
    else loadReqSeq += 1
  }
})
</script>

<style scoped lang="scss">
.learned-flow-panel {
  margin-bottom: 12px;
  padding: 12px 14px;
  border: 1px solid var(--border-divider);
  border-radius: 12px;

  &__header p {
    margin: 4px 0 0;
    font-size: 12px;
    line-height: 1.6;
    color: var(--text-secondary);
  }

  &__list {
    margin: 10px 0 0;
    padding: 0;
    list-style: none;
  }

  &__item {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    padding: 8px 0;
    border-top: 1px solid var(--border-divider);
  }

  &__copy {
    display: flex;
    flex-direction: column;
    min-width: 0;

    small {
      margin-top: 2px;
      color: var(--text-secondary);
    }
  }

  &__actions {
    display: flex;
    flex-shrink: 0;
    align-items: center;
    gap: 8px;
  }
}
.flow-empty { display:grid; justify-items:center; gap:12px; padding-top:18vh; font-size:13px; color:var(--text-muted); }
.flow-empty strong { color:var(--text-primary); font-size:17px; }
.flow-empty .el-icon { font-size:26px; padding:15px; border-radius:18px; color:var(--brand-active); background:var(--brand-selected-bg); }
</style>
