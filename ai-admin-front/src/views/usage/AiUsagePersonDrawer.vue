<script setup lang="ts">
import { ref, watch } from 'vue'
import { User } from '@element-plus/icons-vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import type { AiUsagePerson, AiUsageReport, EvidenceSelection } from '@/types/mcp'
import AiUsageEvidence from './AiUsageEvidence.vue'
import { approvalParts, channelLabel, formatCount, formatDateTime, formatRate, completionRate } from './aiUsageView'

defineProps<{ selected: AiUsagePerson | null; report: AiUsageReport; scopeLabel: string }>()
const drawerOpen = defineModel<boolean>({ required: true })
const evidence = ref<EvidenceSelection | null>(null)
watch(drawerOpen, (open) => { if (!open) evidence.value = null })
</script>

<template>
  <AppDrawer
    v-model="drawerOpen"
    :title="selected ? `${selected.name}的使用详情` : '员工使用详情'"
    :description="scopeLabel"
    size="min(680px, 96vw)"
    destroy-on-close
  >
    <div v-if="selected" class="person-detail">
      <div class="person-identity">
        <el-icon aria-hidden="true"><User /></el-icon>
        <div class="cell-stack">
          <strong>{{ selected.name }}</strong>
          <small>{{ selected.accounts.join('、') || '暂无关联账号' }}</small>
        </div>
      </div>
      <section class="detail-figures" aria-label="使用概览">
        <div>
          <span>业务系统内对话</span>
          <strong>{{ report.embedIncluded ? formatCount(selected.embedRuns) : '—' }}</strong>
          <small>
            {{ report.embedIncluded ? `${formatCount(selected.embedSessions)} 个会话` : '未纳入统计' }}
            <template v-if="report.embedIncluded && selected.embedFailed">
              · 失败 {{ formatCount(selected.embedFailed) }}
            </template>
          </small>
        </div>
        <div>
          <span>外部工具调用</span>
          <strong>{{ formatCount(selected.toolCalls) }}</strong>
          <small>成功率 {{ formatRate(selected.toolCalls, selected.toolFailed) }}</small>
        </div>
        <div>
          <span>助手调用</span>
          <strong>{{ formatCount(selected.assistantCalls) }}</strong>
          <small>失败 {{ formatCount(selected.assistantFailed) }}</small>
        </div>
        <div>
          <span>写操作审批</span>
          <strong>{{ formatCount(selected.approvals.submitted) }}</strong>
          <small v-if="selected.approvals.submitted" class="approval-lines">
            <span v-for="part in approvalParts(selected.approvals)" :key="part">{{ part }}</span>
          </small>
          <small v-else>无审批记录</small>
        </div>
      </section>
      <section>
        <h3>用过的 AI 工具</h3>
        <div class="tag-row">
          <el-tag
            v-for="item in selected.channels"
            :key="item"
            :type="item === 'EMBED' ? 'info' : 'primary'"
            effect="light"
          >
            {{ channelLabel(item) }}
          </el-tag>
        </div>
        <p class="muted">
          业务系统：{{ selected.systems.join('、') || '—' }}
          <br />
          最近使用：{{ formatDateTime(selected.lastActiveAt) }}
        </p>
      </section>
      <section>
        <h3>常办的事</h3>
        <div v-if="selected.topOperations.length" class="detail-operations">
          <el-table :data="selected.topOperations" size="small">
            <el-table-column label="业务操作" min-width="200">
              <template #default="{ row }">
                <div class="cell-stack">
                  <strong :title="row.toolName">{{ row.label }}</strong>
                  <small>{{ row.systemName }}</small>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="外部" width="60" align="right">
              <template #default="{ row }">{{ formatCount(row.calls) }}</template>
            </el-table-column>
            <el-table-column label="助手" width="60" align="right">
              <template #default="{ row }">{{ formatCount(row.assistantCalls) }}</template>
            </el-table-column>
            <el-table-column label="调用失败" width="82" align="right">
              <template #default="{ row }">
                <span :class="{ danger: row.failed || row.assistantFailed }">{{ formatCount(row.failed + row.assistantFailed) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="提交审批" width="80" align="right">
              <template #default="{ row }">{{ formatCount(row.writes) }}</template>
            </el-table-column>
          </el-table>
        </div>
        <p v-else class="muted">暂无业务操作记录。</p>
      </section>
      <section>
        <h3>查看明细</h3>
        <p v-if="report.embedIncluded && selected.embedRuns" class="muted">
          已结束对话完成率 {{ completionRate(selected.outcomes) }} · 完成 {{ selected.outcomes.completed }}
          <template v-if="selected.outcomes.failed"> · 失败 {{ selected.outcomes.failed }}</template>
          <template v-if="selected.outcomes.timedOut"> · 超时 {{ selected.outcomes.timedOut }}</template>
          <template v-if="selected.outcomes.cancelled"> · 取消 {{ selected.outcomes.cancelled }}</template>
          <template v-if="selected.outcomes.suspended"> · 等待 {{ selected.outcomes.suspended }}</template>
          <template v-if="selected.outcomes.running"> · 运行中 {{ selected.outcomes.running }}</template>
        </p>
        <div class="detail-links">
          <template v-if="selected.businessUserId">
            <LiquidGlassButton v-if="selected.toolCalls" @click="evidence = { kind: 'CALL', businessUserId: selected.businessUserId, title: selected.name + ' · 外部工具调用' }">
              外部工具调用记录
            </LiquidGlassButton>
            <LiquidGlassButton v-if="selected.assistantCalls" @click="evidence = { kind: 'ASSISTANT', businessUserId: selected.businessUserId, title: selected.name + ' · 助手调用' }">
              助手调用记录
            </LiquidGlassButton>
            <LiquidGlassButton v-if="selected.approvals.submitted" @click="evidence = { kind: 'APPROVAL', businessUserId: selected.businessUserId, title: selected.name + ' · 写操作审批' }">
              写操作审批记录
            </LiquidGlassButton>
          </template>
          <template v-else>
            <LiquidGlassButton v-for="id in selected.connectionIds" :key="id" @click="evidence = { kind: 'CALL', connectionId: id, title: '连接 ' + id }">
              查看连接 {{ id }} 的调用
            </LiquidGlassButton>
          </template>
          <template v-if="report.embedIncluded">
            <LiquidGlassButton v-for="(account, i) in selected.chatAccounts" :key="i"
              @click="evidence = { kind: 'CHAT', title: selected.name + ' · 系统内对话', tenantId: account.tenantId,
                appId: account.appId, userId: account.externalUserId, globalId: account.globalUserId, projectCode: account.projectCode }">
              业务系统内对话 · {{ account.projectCode || account.appId }} · {{ account.externalUserId }}
            </LiquidGlassButton>
          </template>
        </div>
      </section>
    </div>
    <AiUsageEvidence v-if="drawerOpen" v-model="evidence" :report="report" />
  </AppDrawer>
</template>

<style scoped lang="scss">
.cell-stack {
  min-width: 0;
}
.cell-stack strong,
.cell-stack small {
  display: block;
  overflow-wrap: anywhere;
}
.cell-stack strong {
  color: var(--text-primary);
  font-weight: 600;
}
.cell-stack small {
  margin-top: 4px;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.5;
}
.tag-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.muted {
  color: var(--text-muted);
}
.danger,
.cell-stack .danger {
  color: var(--status-danger);
}
.warning {
  color: var(--status-warning);
}
.person-detail {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 16px;
}
.person-identity {
  display: flex;
  align-items: center;
  gap: 12px;
}
.person-identity > .el-icon {
  color: var(--brand-on-surface);
  font-size: 28px;
}
.person-detail h3 {
  margin: 0 0 8px;
  color: var(--text-primary);
  font-size: 14px;
}
.person-detail p {
  margin: 6px 0;
  font-size: 13px;
  line-height: 1.7;
}
.detail-figures {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}
.detail-figures > div {
  display: grid;
  align-content: start;
  gap: 6px;
  padding-inline-end: 12px;
}
.detail-figures > div + div {
  padding-inline-start: 12px;
  border-inline-start: 1px solid var(--border-divider);
}
.detail-figures span,
.detail-figures small {
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 1.6;
}
.approval-lines { display: flex; flex-wrap: wrap; gap: 0 8px; }
.approval-lines span { white-space: nowrap; }
.detail-figures strong {
  color: var(--text-primary);
  font-size: 24px;
  font-variant-numeric: tabular-nums;
}
.detail-operations {
  min-width: 0;
  overflow-x: auto;
}
.detail-links {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

@media (max-width: 600px) {
  .detail-figures { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .detail-figures > div:nth-child(odd) { padding-inline-start: 0; border-inline-start: none; }
  .detail-figures > div:nth-child(even) { padding-inline-end: 0; }
}
</style>
