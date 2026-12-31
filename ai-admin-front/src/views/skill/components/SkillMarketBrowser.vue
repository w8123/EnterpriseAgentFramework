<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Search } from '@element-plus/icons-vue'
import { listSkillMarketImports, listSkillMarketSources, searchSkillMarket } from '@/api/skillMarket'
import type { SkillMarketImportOrigin, SkillMarketItem, SkillMarketSearchResult, SkillMarketSource } from '@/types/skillMarket'
import {
  LiquidGlassButton, LiquidGlassEmptyState, LiquidGlassInput, LiquidGlassNotice, LiquidGlassSelect,
} from '@/components/common/liquid-glass'
import StatusTag from '@/components/common/StatusTag.vue'
import { extractErrorMessage, shortSha, trustLabel, trustTone } from '../skillMarketPresentation'
import SkillMarketCard from './SkillMarketCard.vue'

const props = defineProps<{ active: boolean; canImportSkills: boolean }>()
const emit = defineEmits<{
  inspect: [item: SkillMarketItem]
  source: [url: string, key: string]
  github: []
  open: [origin: SkillMarketImportOrigin]
}>()

// Market discovery, curated sources & import records
const marketSection = ref<'discover' | 'sources' | 'imports'>('discover')
const marketQuery = ref('agent')
const marketOwner = ref('')
const marketTrustFilter = ref('')
const marketPage = ref(1)
const marketPageSize = ref(6)
const marketSearchLoading = ref(false)
const marketSearchError = ref('')
const marketSearchResult = ref<SkillMarketSearchResult | null>(null)
const marketSources = ref<SkillMarketSource[]>([])
const marketSourcesLoading = ref(false)
const marketImports = ref<SkillMarketImportOrigin[]>([])
const marketImportsLoading = ref(false)

const marketModeLabel = computed(() => ({
  OFFICIAL_V1: 'skills.sh 官方 API',
  LEGACY_PUBLIC_SEARCH: 'skills.sh 公共发现',
  SOURCE_DISCOVERY_ONLY: '精选来源模式',
}[marketSearchResult.value?.mode || ''] || marketSearchResult.value?.mode || '发现源待连接'))

const filteredMarketItems = computed(() => {
  const items = marketSearchResult.value?.items || []
  if (!marketTrustFilter.value) return items
  if (marketTrustFilter.value === 'COMMUNITY') {
    return items.filter(item => ['COMMUNITY', 'AGGREGATED'].includes(item.trustLevel))
  }
  return items.filter(item => item.trustLevel === marketTrustFilter.value)
})

const pagedMarketItems = computed(() => {
  const start = (marketPage.value - 1) * marketPageSize.value
  return filteredMarketItems.value.slice(start, start + marketPageSize.value)
})

const sectionError = ref('')
let searchRevision = 0
watch(() => props.active, active => {
  if (active && marketSection.value === 'discover' && !marketSearchResult.value && !marketSearchLoading.value) {
    void runMarketSearch()
  }
}, { immediate: true })

async function runMarketSearch() {
  const revision = ++searchRevision
  marketSearchLoading.value = true
  marketSearchError.value = ''
  try {
    const { data } = await searchSkillMarket({
      query: marketQuery.value.trim() || undefined,
      owner: marketOwner.value.trim() || undefined,
      limit: 36,
    })
    if (revision !== searchRevision) return
    marketSearchResult.value = data
    marketPage.value = 1
  } catch (error) {
    if (revision !== searchRevision) return
    marketSearchError.value = extractErrorMessage(error, 'Skill 精选市场发现源暂时不可用')
    marketSearchResult.value = null
  } finally {
    if (revision === searchRevision) marketSearchLoading.value = false
  }
}

async function resetMarketFilters() {
  marketQuery.value = 'agent'
  marketOwner.value = ''
  marketTrustFilter.value = ''
  marketPage.value = 1
  await runMarketSearch()
}

async function switchMarketSection(section: 'discover' | 'sources' | 'imports') {
  marketSection.value = section
  sectionError.value = ''
  if (section === 'sources' && !marketSources.value.length && !marketSourcesLoading.value) {
    marketSourcesLoading.value = true
    try {
      const { data } = await listSkillMarketSources()
      marketSources.value = Array.isArray(data) ? data : []
    } catch (error) {
      marketSources.value = []
      if (marketSection.value === 'sources') sectionError.value = extractErrorMessage(error, '精选来源加载失败，请重试。')
    } finally {
      marketSourcesLoading.value = false
    }
  } else if (section === 'imports' && !marketImportsLoading.value) {
    marketImportsLoading.value = true
    try {
      const { data } = await listSkillMarketImports()
      marketImports.value = Array.isArray(data) ? data : []
    } catch (error) {
      marketImports.value = []
      if (marketSection.value === 'imports') sectionError.value = extractErrorMessage(error, 'Skill 导入记录加载失败，请重试。')
    } finally {
      marketImportsLoading.value = false
    }
  }
}

function formatDate(value?: string | null) {
  if (!value) return '—'
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString('zh-CN', { hour12: false })
}

function visibilityReadLabel(visibility?: string | null) {
  return ({
    INDEPENDENT: '独立授权',
    PRIVATE: '私有（仅自己）',
    PROJECT: '项目内',
    PUBLIC: '全平台公开',
    SHARED: '全平台共享',
  } as Record<string, string>)[visibility || ''] || visibility || '—'
}

</script>

<template>
  <div class="market-tab-shell">
    <div class="market-subnav" role="group" aria-label="精选市场分区">
      <button
        type="button"
        :class="['market-subnav-pill', { 'is-active': marketSection === 'discover' }]"
        :aria-pressed="marketSection === 'discover'"
        @click="switchMarketSection('discover')"
      >
        发现 Skill
      </button>
      <button
        type="button"
        :class="['market-subnav-pill', { 'is-active': marketSection === 'sources' }]"
        :aria-pressed="marketSection === 'sources'"
        @click="switchMarketSection('sources')"
      >
        精选来源
      </button>
      <button
        type="button"
        :class="['market-subnav-pill', { 'is-active': marketSection === 'imports' }]"
        :aria-pressed="marketSection === 'imports'"
        @click="switchMarketSection('imports')"
      >
        导入记录
      </button>
    </div>

    <p v-if="sectionError" role="alert">
      {{ sectionError }}
      <el-button link type="primary" @click="switchMarketSection(marketSection)">重试</el-button>
    </p>
    <template v-else-if="marketSection === 'discover'">
      <LiquidGlassNotice source="backdrop" class="market-boundary-note" title="安全边界">
        安装量仅作发现信号；点击「检查并导入」会从公共 GitHub 按精确 Commit 读取真实 SKILL.md 与文件树，导入不会自动发布或自动执行脚本。
      </LiquidGlassNotice>

      <div class="market-filter-row">
        <LiquidGlassInput
          v-model="marketQuery"
          clearable
          :prefix-icon="Search"
          class="market-query-input"
          placeholder="搜索 Skill 名称、用途或关键词"
          aria-label="搜索 Skill"
          @keydown.enter="!$event.isComposing && $event.keyCode !== 229 && runMarketSearch()"
        />
        <LiquidGlassInput
          v-model="marketOwner"
          clearable
          class="market-owner-input"
          placeholder="限定 GitHub owner"
          aria-label="GitHub owner"
          @keydown.enter="!$event.isComposing && $event.keyCode !== 229 && runMarketSearch()"
        />
        <LiquidGlassSelect
          v-model="marketTrustFilter"
          clearable
          class="market-trust-select"
          placeholder="来源可信度"
          aria-label="来源可信度"
          @change="marketPage = 1"
        >
          <el-option label="官方来源" value="OFFICIAL" />
          <el-option label="精选验证" value="VERIFIED" />
          <el-option label="社区与聚合" value="COMMUNITY" />
        </LiquidGlassSelect>
        <LiquidGlassButton type="primary" :icon="Search" :loading="marketSearchLoading" @click="runMarketSearch">
          搜索
        </LiquidGlassButton>
        <el-button text @click="resetMarketFilters">重置</el-button>
      </div>

      <div v-if="marketSearchResult" class="market-source-meta">
        <span>
          <strong>{{ marketSearchResult.provider }}</strong>
          <small>{{ marketModeLabel }} · 共 {{ filteredMarketItems.length }} 个结果</small>
        </span>
        <small>{{ marketSearchResult.message || '上游仅提供发现索引，制品将从 GitHub 重新解析并校验摘要。' }}</small>
      </div>

      <LiquidGlassNotice v-if="marketSearchError" type="error" :title="marketSearchError" source="backdrop" />

      <div v-loading="marketSearchLoading" class="market-discover-body">
        <div v-if="pagedMarketItems.length" class="market-card-grid">
          <SkillMarketCard
            v-for="item in pagedMarketItems"
            :key="`${item.source}:${item.id}`"
            :item="item"
            :can-import="canImportSkills"
            @inspect="emit('inspect', $event)"
          />
        </div>
        <LiquidGlassEmptyState
          v-else-if="!marketSearchLoading"
          title="暂未发现匹配的外部 Skill"
          description="可更换搜索关键词，或切换到「从 GitHub 仓库导入」直接检查公开仓库地址。"
        >
          <LiquidGlassButton v-if="canImportSkills" @click="emit('github')">从 GitHub 仓库导入</LiquidGlassButton>
        </LiquidGlassEmptyState>
      </div>

      <div v-if="filteredMarketItems.length > marketPageSize" class="market-pagination">
        <el-pagination
          v-model:current-page="marketPage"
          :page-size="marketPageSize"
          :total="filteredMarketItems.length"
          layout="total, prev, pager, next"
          small
          background
        />
      </div>
    </template>

    <template v-else-if="marketSection === 'sources'">
      <el-table v-loading="marketSourcesLoading" :data="marketSources" row-key="sourceKey" size="small" max-height="380">
        <el-table-column label="来源名称" min-width="200">
          <template #default="{ row }">
            <div class="market-cell-stack">
              <strong>{{ row.displayName }}</strong>
              <code>{{ row.sourceKey }}</code>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="来源说明" min-width="230" show-overflow-tooltip>
          <template #default="{ row }">
            <span>{{ row.description || 'ReachAI 管理的外部 Skill 发现来源。' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="可信度" width="110">
          <template #default="{ row }">
            <StatusTag :label="trustLabel(row.trustLevel)" :tone="trustTone(row.trustLevel)" />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="160" align="right">
          <template #default="{ row }">
            <div class="market-row-actions">
              <a
                v-if="row.repositoryUrl || row.baseUrl"
                :href="row.repositoryUrl || row.baseUrl || '#'"
                target="_blank"
                rel="noopener noreferrer"
              >查看来源</a>
              <el-button
                v-if="row.repositoryUrl"
                link
                type="primary"
                size="small"
                :disabled="!canImportSkills || !row.supportsImport"
                @click="emit('source', row.repositoryUrl, row.sourceKey)"
              >检查仓库</el-button>
            </div>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="尚未配置精选来源" :image-size="64" />
        </template>
      </el-table>
    </template>

    <template v-else>
      <el-table v-loading="marketImportsLoading" :data="marketImports" row-key="id" size="small" max-height="380">
        <el-table-column label="Skill" min-width="200">
          <template #default="{ row }">
            <div class="market-cell-stack">
              <strong>{{ row.publisher }}/{{ row.name }}</strong>
              <small>v{{ row.version }} · {{ visibilityReadLabel(row.visibility) }}</small>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="上游证据" min-width="250">
          <template #default="{ row }">
            <div class="market-cell-stack">
              <strong>{{ row.repository }}</strong>
              <code>{{ shortSha(row.sourceCommitSha) }} · {{ row.sourceRoot || '仓库根目录' }}</code>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="导入时间" width="164">
          <template #default="{ row }">{{ formatDate(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="96" align="right">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="emit('open', row)">进入评审</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="还没有从外部市场引入过 Skill" :image-size="64" />
        </template>
      </el-table>
    </template>
  </div>
</template>

<style scoped lang="scss">
.market-subnav-pill:focus-visible { outline: 2px solid var(--border-focus); outline-offset: 2px; }
.market-tab-shell {
  display: grid;
  gap: 12px;
}

.market-subnav {
  display: inline-flex;
  flex-wrap: wrap;
  gap: 6px;
}

.market-subnav-pill {
  padding: 5px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-control);
  color: var(--text-secondary);
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
  transition: all 0.14s ease;

  &:hover {
    color: var(--text-primary);
    border-color: rgb(var(--brand-primary-rgb) / 0.35);
  }

  &.is-active {
    background: var(--brand-primary);
    border-color: var(--brand-primary);
    color: var(--text-on-brand);
  }
}

.market-filter-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.market-query-input {
  flex: 1 1 240px;
}

.market-owner-input {
  flex: 0 1 160px;
}

.market-trust-select {
  flex: 0 1 150px;
}

.market-source-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
  color: var(--text-muted);

  > span {
    display: inline-flex;
    align-items: baseline;
    gap: 8px;
  }

  strong {
    color: var(--text-primary);
  }
}

.market-discover-body {
  min-height: 160px;
}

.market-card-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(100%, 260px), 1fr));
  gap: 12px;
}

.market-pagination {
  display: flex;
  justify-content: flex-end;
}

.market-cell-stack {
  display: grid;
  gap: 2px;

  code, small {
    color: var(--text-muted);
    font-size: 11px;
  }
}

.market-row-actions {
  display: inline-flex;
  align-items: center;
  gap: 10px;

  a {
    color: var(--brand-on-surface);
    font-size: 12px;
    text-decoration: none;
  }
}
</style>
