<template>
  <WorkbenchPanel
    v-show="activeConfigSection === 'sandbox'"
    id="agent-config-sandbox"
    class="sandbox-panel"
    title="沙箱与代码执行"
    description="授权 Agent 在独立隔离沙箱中运行已审核 Skill 脚本、处理对话文件或执行受控动态代码。"
    density="compact"
  >
    <template #actions>
      <el-button
        v-if="!isNew && isSandboxPlatformAdmin"
        link
        type="primary"
        data-testid="agent-open-sandbox-records"
        @click="openSandboxRecords"
      >
        沙箱运行记录
        <el-icon class="el-icon--right"><TopRight /></el-icon>
      </el-button>
    </template>

    <div class="sandbox-section-stack">
      <div class="sandbox-master-card" data-testid="agent-sandbox-master-card">
        <div class="sandbox-master-card__copy">
          <div class="sandbox-master-card__title">
            <strong>启用沙箱执行与工作区</strong>
            <StatusTag :label="masterStatusLabel" :tone="masterStatusTone" />
          </div>
          <p>
            开启后，Agent 可按下方授权在隔离沙箱中读写会话文件、运行已授权的 Skill 登记脚本或动态代码。
          </p>
        </div>
        <el-switch
          v-model="sandboxConfig.enabled"
          data-testid="agent-sandbox-enabled"
          :disabled="!canWriteAgent"
          active-text="开启"
          inactive-text="关闭"
          aria-label="启用沙箱执行与工作区"
        />
      </div>

      <LiquidGlassNotice
        v-if="!sandboxConfig.enabled && activeReviewedSkillBindings.length > 0"
        type="warning"
        title="已绑定可执行脚本的 Skill，但沙箱工作区开关尚未开启"
      >
        当前有 {{ activeReviewedSkillBindings.length }} 个 Skill 开启了「沙箱可执行」策略。沙箱关闭期间，这些脚本无法运行。开启后可分别授权读取附件、回传文件和复用工作区。
      </LiquidGlassNotice>

      <section class="sandbox-group">
        <header class="sandbox-group__header">
          <strong>运行沙箱环境</strong>
          <span>不指定时按平台环境绑定与依赖组件自动匹配；依赖缺失将阻断保存与发布</span>
        </header>
        <SandboxEnvironmentSelect
          v-model="sandboxConfig.environmentId"
          :options="sandboxOptions"
          :loading="sandboxOptionsLoading"
          :load-error="sandboxOptionsError"
          :can-select="canWriteAgent && canSelectSandboxEnv"
          :disabled="!canWriteAgent || !sandboxExecutionActive"
          :execution-enabled="sandboxExecutionActive"
          :required-languages="sandboxRequiredLanguages"
          :required-components="sandboxRequiredComponents"
          :skill-identities="sandboxSkillIdentities"
          :requires-dynamic-code="sandboxRequiresDynamicCode"
          @retry="reloadSandboxOptions"
        />
      </section>

      <section class="sandbox-group">
        <header class="sandbox-group__header">
          <strong>会话文件能力</strong>
          <span>控制沙箱工作区与员工对话附件、生成交付物之间的流转权限</span>
        </header>
        <div class="sandbox-toggle-grid">
          <label class="sandbox-toggle-item" :class="{ 'is-disabled': !canEditFileFlags }">
            <div class="sandbox-toggle-item__copy">
              <strong>读取上传文件</strong>
              <p>允许沙箱读取用户在当前对话上传的 Excel、CSV、文档等附件。</p>
            </div>
            <el-switch
              v-model="sandboxConfig.readFiles"
              data-testid="agent-sandbox-read-files"
              :disabled="!canEditFileFlags"
              aria-label="读取上传文件"
            />
          </label>

          <label class="sandbox-toggle-item" :class="{ 'is-disabled': !canEditFileFlags }">
            <div class="sandbox-toggle-item__copy">
              <strong>图片理解</strong>
              <p>把本轮勾选的 PNG 原图发送给主模型。请先在模型中心验证视觉能力。</p>
            </div>
            <el-switch v-model="sandboxConfig.visionEnabled" :disabled="!canEditFileFlags || !sandboxConfig.readFiles" aria-label="图片理解" />
          </label>
          <label class="sandbox-toggle-item" :class="{ 'is-disabled': !canEditFileFlags }">
            <div class="sandbox-toggle-item__copy">
              <strong>产出交付文件</strong>
              <p>允许沙箱回传生成的报表、Office 文档或图表供对话下载。</p>
            </div>
            <el-switch
              v-model="sandboxConfig.writeFiles"
              data-testid="agent-sandbox-write-files"
              :disabled="!canEditFileFlags"
              aria-label="产出交付文件"
            />
          </label>

          <label class="sandbox-toggle-item" :class="{ 'is-disabled': !canEditFileFlags }">
            <div class="sandbox-toggle-item__copy">
              <strong>跨轮次复用文件</strong>
              <p>允许后续对话轮次继续读取并修改本会话已产出的交付文件。</p>
            </div>
            <el-switch
              v-model="sandboxConfig.reuseFiles"
              data-testid="agent-sandbox-reuse-files"
              :disabled="!canEditFileFlags"
              aria-label="跨轮次复用文件"
            />
          </label>
        </div>
      </section>

      <section class="sandbox-group">
        <header class="sandbox-group__header">
          <div class="sandbox-group__title-row">
            <strong>动态代码执行授权</strong>
            <StatusTag
              :label="canGenerateDynamicCode ? '平台管理员可配置' : '仅平台管理员可开启'"
              :tone="canGenerateDynamicCode ? 'info' : 'neutral'"
            />
          </div>
          <span>开启后允许模型按任务需要编写完整程序并在独立沙箱内运行（执行记录记为 agent/{{ form.keySlug || agentId || '标识' }}）</span>
        </header>

        <div class="sandbox-toggle-grid is-two-col">
          <label class="sandbox-toggle-item" :class="{ 'is-disabled': !canEditDynamicCode }">
            <div class="sandbox-toggle-item__copy">
              <strong>Python 动态代码</strong>
              <p>授权在隔离沙箱中运行 Python 3 程序处理数据计算与报表生成。</p>
            </div>
            <el-switch
              v-model="sandboxConfig.python"
              data-testid="agent-sandbox-python"
              :disabled="!canEditDynamicCode"
              aria-label="允许 Python 动态代码"
            />
          </label>

          <label class="sandbox-toggle-item" :class="{ 'is-disabled': !canEditDynamicCode }">
            <div class="sandbox-toggle-item__copy">
              <strong>JavaScript 动态代码</strong>
              <p>授权在隔离沙箱中运行 Node.js 程序处理结构转换与脚本逻辑。</p>
            </div>
            <el-switch
              v-model="sandboxConfig.javascript"
              data-testid="agent-sandbox-javascript"
              :disabled="!canEditDynamicCode"
              aria-label="允许 JavaScript 动态代码"
            />
          </label>
        </div>

        <p v-if="!canGenerateDynamicCode" class="sandbox-permission-note" data-testid="agent-dynamic-code-readonly-note">
          动态代码权限仅对全局 <code>platform:admin</code> 开放，且后端保存/发布时将再次复核。
        </p>
      </section>

      <section class="sandbox-group">
        <header class="sandbox-group__header">
          <div class="sandbox-group__title-row">
            <strong>已绑定 Skill 脚本独立授权</strong>
            <el-button link type="primary" size="small" @click="showConfigSection('skills')">
              前往 Skill 分区管理
            </el-button>
          </div>
          <span>每个含脚本的 Skill 版本需独立授权（skill:script:approve）；更换 Skill 版本后自动重置为暂不执行</span>
        </header>

        <div v-if="!scriptCapableBindings.length" class="sandbox-skill-empty">
          当前未绑定包含可执行脚本的 Skill。不含脚本的纯说明型 Skill 无需沙箱授权即可正常加载。
        </div>

        <div v-else class="sandbox-skill-list">
          <div
            v-for="row in scriptCapableBindings"
            :key="row.skillVersionId"
            class="sandbox-skill-row"
            data-testid="agent-sandbox-skill-row"
          >
            <div class="sandbox-skill-row__info">
              <div class="sandbox-skill-row__head">
                <strong>{{ row.displayName || row.name }}</strong>
                <span class="sandbox-skill-row__ver">v{{ row.version }}</span>
                <StatusTag
                  :label="row.scriptPolicy === 'SANDBOX_REVIEWED' ? '沙箱可执行' : '暂不执行脚本'"
                  :tone="row.scriptPolicy === 'SANDBOX_REVIEWED' ? 'success' : 'warning'"
                />
              </div>
              <div class="sandbox-skill-row__meta">
                <span>{{ row.publisher }}/{{ row.name }}</span>
                <template v-if="skillRequirementsSummary(row)">
                  <span>·</span>
                  <span>依赖：{{ skillRequirementsSummary(row) }}</span>
                </template>
              </div>
            </div>

            <div class="sandbox-skill-row__actions">
              <el-button link type="primary" size="small" @click="openSkillDetail(row)">
                运行要求
              </el-button>
              <el-tooltip
                :disabled="canWriteAgent && canApproveSkillScripts"
                content="需要当前项目 Agent 写权限与全局 skill:script:approve 权限"
                placement="top"
              >
                <el-switch
                  :model-value="row.scriptPolicy === 'SANDBOX_REVIEWED'"
                  size="small"
                  :disabled="!canWriteAgent || !canApproveSkillScripts"
                  :aria-label="`${row.displayName || row.name} 脚本沙箱执行授权`"
                  @change="(val: unknown) => toggleSkillScriptPolicy(row, Boolean(val))"
                />
              </el-tooltip>
            </div>
          </div>
        </div>
      </section>
    </div>
  </WorkbenchPanel>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { TopRight } from '@element-plus/icons-vue'
import SandboxEnvironmentSelect from '@/components/sandbox/SandboxEnvironmentSelect.vue'
import StatusTag from '@/components/common/StatusTag.vue'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import { LiquidGlassNotice } from '@/components/common/liquid-glass'
import type { AgentSkillBindingConfig } from '@/types/skill'
import { formatSandboxRuntimeLabel } from '@/utils/sandboxConsumer'
import { useAgentEditorContext } from './useAgentEditor'

const {
  isNew,
  agentId,
  form,
  activeConfigSection,
  canWriteAgent,
  skillBindings,
  sandboxConfig,
  sandboxOptions,
  sandboxOptionsLoading,
  sandboxOptionsError,
  isSandboxPlatformAdmin,
  canSelectSandboxEnv,
  canApproveSkillScripts,
  canGenerateDynamicCode,
  reloadSandboxOptions,
  boundSkillSandboxInfo,
  activeReviewedSkillBindings,
  sandboxExecutionActive,
  sandboxRequiresDynamicCode,
  sandboxRequiredLanguages,
  sandboxRequiredComponents,
  sandboxSkillIdentities,
  sandboxEvaluation,
  showConfigSection,
  toggleSkillScriptPolicy,
  openSkillDetail,
  openSandboxRecords,
} = useAgentEditorContext()

const canEditFileFlags = computed(() => Boolean(canWriteAgent.value && sandboxConfig.enabled))
const canEditDynamicCode = computed(() => (
  Boolean(canWriteAgent.value && sandboxConfig.enabled && canGenerateDynamicCode.value)
))

const scriptCapableBindings = computed(() => (
  skillBindings.value.filter(item => Boolean(item.hasScripts || item.scriptPolicy === 'SANDBOX_REVIEWED'))
))

const masterStatusLabel = computed(() => {
  if (!sandboxExecutionActive.value) return '未启用'
  if (sandboxEvaluation.value.blocking) return '依赖未满足'
  return sandboxConfig.enabled ? '已开启' : '仅审核脚本'
})

const masterStatusTone = computed(() => {
  if (!sandboxExecutionActive.value) return 'neutral'
  if (sandboxEvaluation.value.blocking) return 'danger'
  return 'success'
})

function skillRequirementsSummary(row: AgentSkillBindingConfig): string {
  const info = boundSkillSandboxInfo(row)
  const items = [
    ...info.inferredRuntimes.map(formatSandboxRuntimeLabel),
    ...info.required,
  ]
  return [...new Set(items)].join(' / ')
}
</script>

<style scoped lang="scss">
.sandbox-section-stack {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.sandbox-master-card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 14px 16px;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);
}

.sandbox-master-card__copy {
  min-width: 0;

  p {
    margin: 4px 0 0;
    font-size: 12px;
    line-height: 1.5;
    color: var(--text-secondary);
  }
}

.sandbox-master-card__title {
  display: flex;
  align-items: center;
  gap: 8px;

  strong {
    font-size: 14px;
    color: var(--text-primary);
  }
}

.sandbox-group {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-top: 12px;
  border-top: 1px solid var(--border-divider);
}

.sandbox-group__header {
  display: flex;
  flex-direction: column;
  gap: 2px;

  strong {
    font-size: 13px;
    color: var(--text-primary);
  }

  span {
    font-size: 12px;
    line-height: 1.5;
    color: var(--text-secondary);
  }
}

.sandbox-group__title-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.sandbox-toggle-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 10px;

  &.is-two-col {
    grid-template-columns: repeat(auto-fit, minmax(260px, 1fr));
  }
}

.sandbox-toggle-item {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 14px;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);
  cursor: pointer;

  &.is-disabled {
    opacity: 0.72;
    cursor: not-allowed;
  }
}

.sandbox-toggle-item__copy {
  min-width: 0;

  strong {
    display: block;
    font-size: 13px;
    color: var(--text-primary);
  }

  p {
    margin: 4px 0 0;
    font-size: 12px;
    line-height: 1.45;
    color: var(--text-secondary);
  }
}

.sandbox-permission-note {
  margin: 0;
  font-size: 12px;
  color: var(--text-muted);

  code {
    padding: 1px 5px;
    border-radius: var(--radius-sm, 4px);
    background: var(--surface-glass-inset);
    font-family: var(--font-mono, monospace);
    font-size: 11px;
  }
}

.sandbox-skill-empty {
  padding: 12px 14px;
  border-radius: var(--radius-md);
  border: 1px dashed var(--border-subtle);
  font-size: 12px;
  color: var(--text-muted);
}

.sandbox-skill-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.sandbox-skill-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 14px;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);
}

.sandbox-skill-row__info {
  min-width: 0;
  flex: 1;
}

.sandbox-skill-row__head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;

  strong {
    font-size: 13px;
    color: var(--text-primary);
  }
}

.sandbox-skill-row__ver {
  font-family: var(--font-mono, monospace);
  font-size: 12px;
  color: var(--text-secondary);
}

.sandbox-skill-row__meta {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 3px;
  font-size: 12px;
  color: var(--text-secondary);
}

.sandbox-skill-row__actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}
</style>
