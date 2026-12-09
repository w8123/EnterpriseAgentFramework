<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { CopyDocument, Download, Link, Refresh } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { LiquidGlassButton, LiquidGlassSelect } from '@/components/common/liquid-glass'
import { buildPublicSkillDownloadUrl, createAgentSkillDownloadLink } from '@/api/skill'
import type { AgentSkillDownloadLink, AgentSkillSummary, AgentSkillVersion } from '@/types/skill'
import { skillScopeLabel, skillStatusLabel } from '@/utils/skillLabels'
import {
  buildSkillInstallSnippets,
  SKILL_INSTALL_TOOLS,
  type SkillInstallTool,
} from '../skillInstallGuide'

const props = defineProps<{
  skill: AgentSkillSummary
  version: AgentSkillVersion
  compact?: boolean
}>()

const emit = defineEmits<{
  download: []
}>()

const installMode = ref<'prompt' | 'url' | 'cli'>('prompt')
const selectedTool = ref<SkillInstallTool>('claude')
const publicLinkMode = ref<'latest' | 'pinned'>('latest')
const ttlSeconds = ref(86400)
const generating = ref(false)
const temporaryLink = ref<AgentSkillDownloadLink | null>(null)
let requestSeq = 0

const ttlOptions = [
  { label: '1 小时内有效', value: 3600 },
  { label: '24 小时内有效（推荐）', value: 86400 },
  { label: '7 天内有效', value: 604800 },
]

const isPublished = computed(() => props.version.status === 'PUBLISHED')
const isPublicSkill = computed(() => props.skill.visibility === 'PUBLIC')

const activeDownloadUrl = computed(() => {
  if (!isPublished.value) return ''
  if (isPublicSkill.value) {
    return buildPublicSkillDownloadUrl(
      props.skill,
      publicLinkMode.value === 'pinned' ? props.version.version : null,
    )
  }
  return temporaryLink.value?.url || ''
})

const installSnippets = computed(() => {
  if (!activeDownloadUrl.value) return null
  return buildSkillInstallSnippets({
    skillName: props.skill.name,
    displayName: props.skill.displayName,
    version: isPublicSkill.value && publicLinkMode.value === 'latest'
      ? (props.skill.defaultVersion || props.version.version)
      : props.version.version,
    downloadUrl: activeDownloadUrl.value,
    tool: selectedTool.value,
  })
})

const activeSnippet = computed(() => {
  const s = installSnippets.value
  if (!s) return null
  if (installMode.value === 'url') {
    return { title: 'ZIP 下载直链', text: s.downloadUrl, buttonLabel: '复制下载链接' }
  }
  if (installMode.value === 'cli') {
    return { title: `终端安装到 ${s.toolLabel}`, text: s.shellCommand, buttonLabel: '复制终端命令' }
  }
  return { title: `发给 ${s.toolLabel}（先看后装）`, text: s.aiPrompt, buttonLabel: '复制安装指令' }
})

watch([() => props.skill.id, () => props.version.id], () => {
  requestSeq += 1
  temporaryLink.value = null
  generating.value = false
  publicLinkMode.value = 'latest'
})

async function generateTemporaryLink() {
  const currentSeq = ++requestSeq
  generating.value = true
  try {
    const { data } = await createAgentSkillDownloadLink(props.skill.id, props.version.id, {
      ttlSeconds: ttlSeconds.value,
    })
    if (currentSeq !== requestSeq) return
    temporaryLink.value = data
    ElMessage.success('已生成临时下载链接')
  } finally {
    if (currentSeq === requestSeq) {
      generating.value = false
    }
  }
}

async function copySnippet(text: string, label: string) {
  try {
    if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
    } else {
      const textarea = document.createElement('textarea')
      textarea.value = text
      textarea.style.position = 'fixed'
      textarea.style.opacity = '0'
      document.body.appendChild(textarea)
      textarea.select()
      document.execCommand('copy')
      textarea.remove()
    }
    ElMessage.success(`已复制${label}`)
  } catch {
    ElMessage.error('复制失败，请手动选中复制')
  }
}

function formatExpiry(value?: string | null) {
  return value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '—'
}
</script>

<template>
  <div :class="['skill-install-panel', { 'is-compact': compact }]">
    <div v-if="!isPublished" class="skill-install-notice">
      <strong>该版本尚未发布</strong>
      <p>
        当前版本 v{{ version.version }} 状态为「{{ skillStatusLabel(version.status) }}」。
        审核并发布后，即可获取给 Claude Code、Codex、Cursor、Antigravity 使用的安装链接。
      </p>
      <div class="skill-install-notice__actions">
        <slot name="unpublished-actions" />
        <LiquidGlassButton size="small" :icon="Download" @click="emit('download')">
          下载 ZIP
        </LiquidGlassButton>
      </div>
    </div>

    <template v-else>
      <div class="skill-install-tabs" role="group" aria-label="安装方式">
        <button type="button" :class="{ 'is-active': installMode === 'prompt' }" @click="installMode = 'prompt'">发给 AI</button>
        <button type="button" :class="{ 'is-active': installMode === 'url' }" @click="installMode = 'url'">下载直链</button>
        <button type="button" :class="{ 'is-active': installMode === 'cli' }" @click="installMode = 'cli'">终端命令</button>
      </div>

      <div v-if="installMode !== 'url'" class="skill-install-tools" role="group" aria-label="目标 AI 工具">
        <button
          v-for="tool in SKILL_INSTALL_TOOLS"
          :key="tool.id"
          type="button"
          :class="{ 'is-active': selectedTool === tool.id }"
          @click="selectedTool = tool.id"
        >
          {{ tool.label }}
        </button>
      </div>

      <div v-if="isPublicSkill" class="skill-install-scope-row">
        <span class="skill-install-scope-label">公开直链版本</span>
        <div class="skill-install-inline-switch" role="group" aria-label="公开链接版本模式">
          <button type="button" :class="{ 'is-active': publicLinkMode === 'latest' }" @click="publicLinkMode = 'latest'">
            默认最新
          </button>
          <button type="button" :class="{ 'is-active': publicLinkMode === 'pinned' }" @click="publicLinkMode = 'pinned'">
            锁定 v{{ version.version }}
          </button>
        </div>
      </div>

      <div v-else class="skill-install-temp-box">
        <div class="skill-install-temp-controls">
          <LiquidGlassSelect v-model="ttlSeconds" size="small" class="skill-install-ttl" aria-label="临时链接有效期">
            <el-option v-for="option in ttlOptions" :key="option.value" :label="option.label" :value="option.value" />
          </LiquidGlassSelect>
          <LiquidGlassButton
            size="small"
            type="primary"
            :icon="temporaryLink ? Refresh : Link"
            :loading="generating"
            @click="generateTemporaryLink"
          >
            {{ temporaryLink ? '重新生成' : '生成限时链接' }}
          </LiquidGlassButton>
        </div>
        <small v-if="temporaryLink?.expiresAt" class="skill-install-expiry is-ready">
          已生成限时链接 · 有效期至 {{ formatExpiry(temporaryLink.expiresAt) }}（撤销版本即失效）
        </small>
        <small v-else class="skill-install-expiry">
          「{{ skillScopeLabel(skill) }}」不直接公开暴露，按需签发限时签名链接即可给外部 AI 工具使用。
        </small>
      </div>

      <section v-if="activeSnippet" class="skill-snippet-box">
        <div class="skill-snippet-box__label">{{ activeSnippet.title }}</div>
        <pre class="skill-snippet-code"><code>{{ activeSnippet.text }}</code></pre>
        <LiquidGlassButton
          type="primary"
          class="skill-snippet-copy-btn"
          :icon="CopyDocument"
          @click="copySnippet(activeSnippet.text, activeSnippet.title)"
        >
          {{ activeSnippet.buttonLabel }}
        </LiquidGlassButton>
      </section>

      <LiquidGlassButton class="skill-download-btn" :icon="Download" @click="emit('download')">
        直接下载 ZIP 包
      </LiquidGlassButton>
    </template>
  </div>
</template>

<style scoped lang="scss">
.skill-install-panel {
  display: grid;
  gap: 11px;
}

.skill-install-notice {
  display: grid;
  gap: 8px;
  padding: 12px 14px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);

  strong {
    font-size: 13px;
    color: var(--text-primary);
  }

  p {
    margin: 0;
    color: var(--text-secondary);
    font-size: 12.5px;
    line-height: 1.55;
  }
}

.skill-install-notice__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  padding-top: 4px;
}

.skill-install-tabs {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  padding: 3px;
  gap: 3px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);

  button {
    padding: 6px 8px;
    border: 0;
    border-radius: 7px;
    background: transparent;
    color: var(--text-secondary);
    font-size: 12px;
    font-weight: 500;
    cursor: pointer;

    &.is-active {
      background: var(--surface-solid-control);
      color: var(--brand-on-surface);
      font-weight: 600;
      box-shadow: var(--shadow-panel);
    }
  }
}

.skill-install-tools {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;

  button {
    padding: 4px 9px;
    border: 1px solid transparent;
    border-radius: var(--radius-sm);
    background: var(--surface-glass-inset);
    color: var(--text-muted);
    font-size: 11.5px;
    font-weight: 500;
    cursor: pointer;

    &.is-active {
      border-color: rgb(var(--brand-primary-rgb) / 0.35);
      background: var(--surface-glass-selected);
      color: var(--brand-on-surface);
    }
  }
}

.skill-install-scope-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
}

.skill-install-scope-label {
  color: var(--text-muted);
}

.skill-install-inline-switch {
  display: inline-flex;
  gap: 4px;

  button {
    padding: 3px 8px;
    border: 0;
    border-radius: var(--radius-sm);
    background: transparent;
    color: var(--text-muted);
    font-size: 11.5px;
    cursor: pointer;

    &.is-active {
      background: var(--surface-glass-selected);
      color: var(--brand-on-surface);
      font-weight: 600;
    }
  }
}

.skill-install-temp-box {
  display: grid;
  gap: 8px;
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
}

.skill-install-temp-controls {
  display: flex;
  align-items: center;
  gap: 8px;
}

.skill-install-ttl {
  flex: 1;
  min-width: 0;
}

.skill-install-expiry {
  color: var(--text-muted);
  font-size: 11.5px;
  line-height: 1.45;

  &.is-ready {
    color: var(--status-success);
  }
}

.skill-snippet-box {
  display: grid;
  gap: 8px;
}

.skill-snippet-box__label {
  color: var(--text-muted);
  font-size: 11.5px;
}

.skill-snippet-code {
  margin: 0;
  max-height: 164px;
  padding: 10px 12px;
  overflow: auto;
  border-radius: var(--radius-md);
  background: var(--code-surface);
  color: var(--code-text);
  font-family: var(--font-family-mono);
  font-size: 11.5px;
  line-height: 1.55;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.skill-snippet-copy-btn,
.skill-download-btn {
  width: 100%;
}
</style>
