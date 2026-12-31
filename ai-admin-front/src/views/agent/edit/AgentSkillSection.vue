<template>
  <div v-show="activeConfigSection === 'skills'" class="binding-page" :class="{ split: options.length > 1 }">
    <AgentBindingLayout label="Skill" :items="options">
      <template #add>
        <el-button v-if="canBindSkills" type="primary" :icon="Plus" @click="openSkillPicker()">
          添加 Skill
        </el-button>
      </template>
      <template #default="{ selected }">
        <WorkbenchPanel
          id="agent-config-skills"
          class="skills-panel"
          title="Skill"
          description="为 Agent 挂载已发布的标准 Skill 说明与资源，固定使用版本与触发方式。"
          density="compact"
        >
          <template v-if="!selected" #actions>
            <el-button v-if="canBindSkills" type="primary" :icon="Plus" @click="openSkillPicker()">
              添加 Skill
            </el-button>
          </template>

          <div v-if="!skillBindings.length" class="capability-empty-state">
            <span class="capability-empty-state__icon is-skill"><el-icon><Guide /></el-icon></span>
            <strong>暂未添加 Skill</strong>
            <p v-if="isNew && independentAgent">先保存独立智能体，再由 Skill 负责人向该智能体授权使用。</p>
            <p v-else>添加已发布的 Skill 后，Agent 会按配置加载对应操作规范与资源。</p>
            <el-button v-if="canBindSkills" plain :icon="Plus" @click="openSkillPicker()">
              添加 Skill
            </el-button>
          </div>

          <div v-else class="skill-binding-workspace">
            <div class="skill-binding-list">
              <article
                v-for="(row, index) in skillBindings"
                v-show="!selected || selected === String(row.skillVersionId)"
                :key="row.skillVersionId"
                class="skill-binding-card"
                :class="{ 'is-disabled': row.enabled === false }"
              >
                <header class="skill-binding-card__header">
                  <span class="skill-binding-card__icon" aria-hidden="true">
                    <el-icon><Guide /></el-icon>
                  </span>

                  <div class="skill-binding-card__identity">
                    <div class="skill-binding-card__title">
                      <strong :title="row.displayName || row.name">{{ row.displayName || row.name }}</strong>
                      <StatusTag
                        :label="row.publisher === 'reachai' ? '内置可信' : '发布者未验证'"
                        :tone="row.publisher === 'reachai' ? 'success' : 'warning'"
                      />
                    </div>
                    <span class="skill-binding-card__slug" :title="`${row.publisher}/${row.name}`">
                      {{ row.publisher }}/{{ row.name }}
                    </span>
                  </div>

                  <div class="skill-binding-card__actions">
                    <div class="skill-binding-card__toggle">
                      <span class="skill-binding-card__state" :class="{ 'is-on': row.enabled !== false }">
                        {{ row.enabled !== false ? '已启用' : '已停用' }}
                      </span>
                      <el-tooltip
                        :disabled="!row.required"
                        content="必须加载的 Skill 不能停用"
                        placement="top"
                      >
                        <el-switch
                          v-model="row.enabled"
                          size="small"
                          :disabled="row.required || !canBindSkills"
                          :aria-label="`启用 ${row.displayName || row.name}`"
                        />
                      </el-tooltip>
                    </div>

                    <el-dropdown v-if="canBindSkills" trigger="click">
                      <el-button link :icon="MoreFilled" aria-label="更多操作" />
                      <template #dropdown>
                        <el-dropdown-menu>
                          <el-dropdown-item @click="openSkillPicker(index)">更换版本</el-dropdown-item>
                          <el-dropdown-item :disabled="index === 0" @click="moveSkillBinding(index, -1)">
                            上移
                          </el-dropdown-item>
                          <el-dropdown-item
                            :disabled="index === skillBindings.length - 1"
                            @click="moveSkillBinding(index, 1)"
                          >
                            下移
                          </el-dropdown-item>
                          <el-dropdown-item divided class="skill-dropdown-danger" @click="removeSkillBinding(index)">
                            移除
                          </el-dropdown-item>
                        </el-dropdown-menu>
                      </template>
                    </el-dropdown>
                  </div>
                </header>

                <div class="skill-binding-card__controls">
                  <div class="skill-control-cell">
                    <span class="skill-control-cell__label">使用版本</span>
                    <div class="skill-control-cell__value">
                      <span class="skill-version-badge">v{{ row.version }}</span>
                      <el-button
                        v-if="canBindSkills"
                        link
                        type="primary"
                        size="small"
                        class="skill-version-replace"
                        @click="openSkillPicker(index)"
                      >
                        更换版本
                      </el-button>
                    </div>
                  </div>

                  <div class="skill-control-cell">
                    <span class="skill-control-cell__label">使用方式</span>
                    <div class="skill-control-cell__value">
                      <el-select
                        v-model="row.activationMode"
                        size="small"
                        class="skill-activation-select"
                        :disabled="!canBindSkills"
                        :aria-label="`${row.displayName || row.name} 使用方式`"
                      >
                        <el-option label="需要时自动使用" value="MODEL_SELECTED" />
                        <el-option label="每次都使用" value="ALWAYS" />
                        <el-option label="仅明确要求时使用（暂未开放）" value="EXPLICIT" disabled />
                      </el-select>
                    </div>
                  </div>

                  <div class="skill-control-cell">
                    <span class="skill-control-cell__label">脚本策略</span>
                    <div class="skill-control-cell__value skill-script-policy-cell">
                      <el-tooltip :content="scriptPolicyTooltip(row)" placement="top">
                        <StatusTag :label="scriptPolicyLabel(row)" :tone="scriptPolicyTone(row)" />
                      </el-tooltip>
                      <el-tooltip
                        v-if="row.hasScripts"
                        :disabled="canBindSkills && canApproveSkillScripts"
                        content="需要全局 skill:script:approve 权限才能授权执行登记脚本"
                        placement="top"
                      >
                        <el-switch
                          :model-value="row.scriptPolicy === 'SANDBOX_REVIEWED'"
                          size="small"
                          data-testid="agent-skill-script-policy-switch"
                          :disabled="!canBindSkills || !canApproveSkillScripts"
                          :aria-label="`${row.displayName || row.name} 脚本沙箱执行授权`"
                          @change="(val: unknown) => toggleSkillScriptPolicy(row, Boolean(val))"
                        />
                      </el-tooltip>
                      <el-button
                        v-if="row.skillId"
                        link
                        type="primary"
                        size="small"
                        data-testid="agent-skill-open-detail"
                        @click="openSkillDetail(row)"
                      >
                        详情
                      </el-button>
                    </div>
                  </div>

                  <div class="skill-control-cell">
                    <span class="skill-control-cell__label">必须加载</span>
                    <div class="skill-control-cell__value">
                      <el-tooltip
                        content="开启后，如果这个 Skill 无法加载，本次 Agent 运行会直接停止。"
                        placement="top"
                      >
                        <div class="skill-required-control">
                          <el-switch
                            v-model="row.required"
                            size="small"
                            :disabled="!canBindSkills"
                            :aria-label="`${row.displayName || row.name} 必须加载`"
                            @change="handleSkillRequiredChange(row)"
                          />
                          <span :class="{ 'is-active': row.required }">
                            {{ row.required ? '必须' : '可选' }}
                          </span>
                        </div>
                      </el-tooltip>
                    </div>
                  </div>
                </div>
              </article>
            </div>

            <p class="skill-section-hint">
              已锁定所选 Skill 版本，不会随 Skill 更新自动升级；修改保存在草稿中，保存后可先调试再发布。
            </p>
          </div>
        </WorkbenchPanel>
      </template>
    </AgentBindingLayout>
  </div>

  <AppDialog
    v-model="skillPickerVisible"
    :title="skillReplaceTargetIndex == null ? '添加 Skill' : '更换 Skill 版本'"
    description="只显示已经评审并发布的版本。保存后将固定使用所选版本，不会自动升级。"
    width="920px"
    append-to-body
    destroy-on-close
  >
    <div class="skill-picker-toolbar">
      <el-input
        v-model="skillPickerKeyword"
        clearable
        :prefix-icon="Search"
        placeholder="搜索名称、发布方或用途"
        @keyup.enter="loadSkillPicker"
        @clear="loadSkillPicker"
      />
      <span class="skill-picker-count">{{ skillPickerRows.length }} 个可选版本</span>
      <el-button :icon="Search" :loading="skillPickerLoading" @click="loadSkillPicker">搜索</el-button>
    </div>
    <LiquidGlassNotice
      v-if="skillReplaceTargetIndex != null"
      type="info"
      title="更换时只能选择同一个 Skill 的其他版本；如需更换来源，请先移除原有 Skill。"
      source="backdrop"
    />
    <el-table
      v-loading="skillPickerLoading"
      :data="skillPickerRows"
      row-key="rowKey"
      class="skill-picker-table"
      max-height="430"
    >
      <el-table-column label="Skill" min-width="280">
        <template #default="{ row }">
          <div class="skill-picker-identity">
            <div class="skill-picker-identity__head">
              <strong>{{ row.skill.displayName || row.skill.name }}</strong>
              <StatusTag
                :label="row.skill.publisher === 'reachai' ? '内置可信' : '发布者未验证'"
                :tone="row.skill.publisher === 'reachai' ? 'success' : 'warning'"
              />
            </div>
            <span class="skill-picker-slug" :title="`${row.skill.publisher}/${row.skill.name}`">
              {{ row.skill.publisher }}/{{ row.skill.name }}
            </span>
            <small>{{ row.skill.description || '未提供说明' }}</small>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="版本" width="116">
        <template #default="{ row }">
          <span class="skill-version-badge">v{{ row.version.version }}</span>
        </template>
      </el-table-column>
      <el-table-column label="来源" width="100">
        <template #default="{ row }">{{ skillSourceLabel(row.version.sourceType) }}</template>
      </el-table-column>
      <el-table-column label="内容类型" min-width="156">
        <template #default="{ row }">
          <StatusTag
            :label="row.version.hasScripts ? '含脚本 · 暂不执行' : '仅说明与资源'"
            :tone="row.version.hasScripts ? 'warning' : 'success'"
          />
        </template>
      </el-table-column>
      <el-table-column label="操作" width="108" fixed="right" align="right">
        <template #default="{ row }">
          <el-button
            link
            type="primary"
            :disabled="!canChooseSkillRow(row)"
            @click="chooseSkillRow(row)"
          >
            {{ canChooseSkillRow(row) ? (skillReplaceTargetIndex == null ? '添加' : '选用此版本') : '已添加' }}
          </el-button>
        </template>
      </el-table-column>
      <template #empty>
        <el-empty description="没有可添加的已发布 Skill" :image-size="72" />
      </template>
    </el-table>
    <template #footer>
      <LiquidGlassButton @click="skillPickerVisible = false">关闭</LiquidGlassButton>
      <LiquidGlassButton @click="router.push('/skills')">打开 Skill 管理</LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { skillSourceLabel } from '@/utils/skillLabels'
import AgentBindingLayout from './AgentBindingLayout.vue'
import { computed } from 'vue'
import { Guide, MoreFilled, Plus, Search } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import StatusTag from '@/components/common/StatusTag.vue'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import type { StatusTone } from '@/components/common/glassWorkbench'
import { LiquidGlassButton, LiquidGlassNotice } from '@/components/common/liquid-glass'
import type { AgentSkillBindingConfig } from '@/types/skill'
import { useAgentEditorContext } from './useAgentEditor'

const {
  router,
  activeConfigSection,
  skillBindings,
  skillPickerVisible,
  skillPickerKeyword,
  skillPickerLoading,
  skillPickerRows,
  skillReplaceTargetIndex,
  canBindSkills,
  isNew,
  independentAgent,
  canApproveSkillScripts,
  openSkillPicker,
  loadSkillPicker,
  canChooseSkillRow,
  chooseSkillRow,
  toggleSkillScriptPolicy,
  openSkillDetail,
  handleSkillRequiredChange,
  moveSkillBinding,
  removeSkillBinding,
  sandboxExecutionActive,
  sandboxEvaluation,
} = useAgentEditorContext()

function scriptPolicyLabel(row: AgentSkillBindingConfig) {
  if (!row.hasScripts) return '不含脚本'
  if (row.scriptPolicy === 'SANDBOX_REVIEWED') {
    if (row.enabled === false) return '已授权 · 绑定已停用'
    if (!sandboxExecutionActive.value) return '已授权 · 沙箱未开启'
    if (sandboxEvaluation.value.blocking) return '已授权 · 依赖未满足'
    return '沙箱可执行'
  }
  return '含脚本 · 暂不执行'
}

function scriptPolicyTone(row: AgentSkillBindingConfig): StatusTone {
  if (!row.hasScripts) return 'neutral'
  if (scriptPolicyLabel(row) === '沙箱可执行') return 'success'
  return 'warning'
}

function scriptPolicyTooltip(row: AgentSkillBindingConfig) {
  if (!row.hasScripts) return '该版本仅包含说明和资源，不含可执行脚本。'
  if (row.scriptPolicy === 'SANDBOX_REVIEWED') {
    return '已授权登记脚本。启用绑定与沙箱并满足依赖后方可执行，更换版本会重置授权。'
  }
  return canApproveSkillScripts.value
    ? '当前版本只加载说明和资源，开启开关后可在独立沙箱中执行登记脚本。'
    : '当前版本只加载说明和资源，需全局 skill:script:approve 权限授权后方可执行脚本。'
}
const options = computed(() => skillBindings.value.map(row => ({
  id: String(row.skillVersionId),
  title: row.displayName || row.name || String(row.skillVersionId),
  description: 'v' + row.version + (row.enabled === false ? ' · 已停用' : ''),
})))
</script>

<style scoped lang="scss">
.skill-script-policy-cell {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.skills-panel :deep(.workbench-panel__body) {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
}

.capability-empty-state {
  display: grid;
  flex: 1 1 auto;
  min-height: 240px;
  place-items: center;
  align-content: center;
  gap: 10px;
  color: var(--text-primary);
  text-align: center;
}

.capability-empty-state__icon,
.skill-binding-card__icon {
  display: grid;
  width: 42px;
  height: 42px;
  flex: 0 0 42px;
  place-items: center;
  border-radius: 11px;
  color: var(--brand-active);
  background: var(--brand-selected-bg);
  font-size: 19px;
}

.capability-empty-state__icon.is-skill {
  width: 46px;
  height: 46px;
  border-radius: 13px;
  font-size: 21px;
}

.capability-empty-state strong {
  font-size: 14px;
  line-height: 22px;
}

.capability-empty-state p {
  margin: 0 0 4px;
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 19px;
}

.workbench-layout:not(.has-section-nav) .capability-empty-state {
  min-height: 140px;
}

.skill-binding-workspace {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
}

.skill-binding-list {
  display: grid;
  gap: 12px;
  min-width: 0;
}

.skill-binding-card {
  overflow: hidden;
  border: 1px solid var(--border-divider);
  border-radius: var(--radius-lg);
  background: var(--surface-solid-control);
  box-shadow: var(--inner-highlight);
  transition:
    border-color var(--motion-duration-fast) ease,
    opacity var(--motion-duration-fast) ease;

  &:hover {
    border-color: rgb(var(--brand-primary-rgb) / 0.28);
  }

  &.is-disabled {
    .skill-binding-card__icon,
    .skill-binding-card__identity {
      opacity: 0.68;
    }
  }
}

.skill-binding-card__header {
  display: flex;
  min-width: 0;
  align-items: center;
  gap: 12px;
  padding: 14px 16px;
}

.skill-binding-card__identity {
  display: grid;
  gap: 3px;
  min-width: 0;
  flex: 1;
}

.skill-binding-card__title {
  display: flex;
  min-width: 0;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;

  strong {
    overflow: hidden;
    color: var(--text-primary);
    font-size: 14px;
    font-weight: 650;
    line-height: 22px;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
}

.skill-binding-card__slug,
.skill-picker-slug {
  display: block;
  overflow: hidden;
  color: var(--text-muted);
  font-family: var(--font-family-mono);
  font-size: 12px;
  line-height: 18px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.skill-binding-card__actions {
  display: flex;
  flex: 0 0 auto;
  align-items: center;
  gap: 10px;
}

.skill-binding-card__actions .el-button {
  padding: 6px;
}

.skill-binding-card__toggle {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.skill-binding-card__state {
  color: var(--text-muted);
  font-size: 12px;
  line-height: 18px;
  white-space: nowrap;

  &.is-on {
    color: var(--text-secondary);
  }
}

.skill-binding-card__controls {
  display: grid;
  grid-template-columns:
    minmax(144px, 0.92fr)
    minmax(176px, 1.18fr)
    minmax(148px, 1fr)
    minmax(116px, 0.72fr);
  border-top: 1px solid var(--border-divider);
  background: var(--surface-glass-inset);
}

.skill-control-cell {
  display: grid;
  align-content: start;
  gap: 6px;
  min-width: 0;
  padding: 11px 16px;
}

.skill-control-cell + .skill-control-cell {
  border-left: 1px solid var(--border-divider);
}

.skill-control-cell__label {
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 600;
  line-height: 16px;
}

.skill-control-cell__value {
  display: flex;
  min-height: 28px;
  min-width: 0;
  align-items: center;
  gap: 8px;
}

.skill-version-badge {
  display: inline-flex;
  align-items: center;
  height: 24px;
  padding: 0 8px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--surface-solid-control);
  color: var(--text-primary);
  font-family: var(--font-family-mono);
  font-size: 12px;
  font-weight: 600;
  line-height: 1;
  white-space: nowrap;
}

.skill-version-replace {
  padding: 0 2px;
  font-size: 12px;
}

.skill-activation-select {
  width: 100%;
  min-width: 0;
}

.skill-required-control {
  display: inline-flex;
  align-items: center;
  gap: 8px;

  span {
    color: var(--text-muted);
    font-size: 12px;
    line-height: 18px;
    white-space: nowrap;

    &.is-active {
      color: var(--text-primary);
      font-weight: 600;
    }
  }
}

.skill-section-hint {
  margin: auto 0 0;
  padding-top: 4px;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 19px;
}

.skill-picker-toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 12px;
  padding: 8px 10px;
  border: 1px solid var(--border-divider);
  border-radius: 12px;
  background: var(--surface-glass-inset);
}

.skill-picker-toolbar .el-input {
  flex: 1;
  min-width: 0;
}

.skill-picker-count {
  flex: 0 0 auto;
  color: var(--text-muted);
  font-size: 12px;
  white-space: nowrap;
}

.skill-picker-table {
  margin-top: 12px;
}

.skill-picker-identity {
  display: grid;
  gap: 3px;
  min-width: 0;
}

.skill-picker-identity__head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  min-width: 0;

  strong {
    overflow: hidden;
    color: var(--text-primary);
    text-overflow: ellipsis;
    white-space: nowrap;
  }
}

.skill-picker-identity small {
  overflow: hidden;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 18px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

:global(.skill-dropdown-danger) {
  color: var(--status-danger);
}

@media (max-width: 1180px) {
  .skill-binding-card__controls {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .skill-control-cell:nth-child(odd) {
    border-left: 0;
  }

  .skill-control-cell:nth-child(n + 3) {
    border-top: 1px solid var(--border-divider);
  }
}

@media (max-width: 640px) {
  .skill-binding-card__header {
    flex-wrap: wrap;
  }

  .skill-binding-card__actions {
    width: 100%;
    justify-content: space-between;
    padding-top: 8px;
    border-top: 1px solid var(--border-divider);
  }

  .skill-binding-card__controls {
    grid-template-columns: minmax(0, 1fr);
  }

  .skill-control-cell + .skill-control-cell {
    border-left: 0;
    border-top: 1px solid var(--border-divider);
  }
}
.binding-page.split { height:100%; }
.binding-page:not(.split) { min-height:100%; display:flex; flex-direction:column; }
.binding-page:not(.split) > .workbench-panel { flex:1; }
</style>
