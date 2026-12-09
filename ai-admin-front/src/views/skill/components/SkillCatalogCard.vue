<script setup lang="ts">
import { ArrowRight, Document, Link } from '@element-plus/icons-vue'
import { LiquidGlassCard } from '@/components/common/liquid-glass'
import StatusTag from '@/components/common/StatusTag.vue'
import type { AgentSkillSummary } from '@/types/skill'
import { skillScopeLabel, skillSourceLabel, skillStatusLabel, skillStatusTone } from '@/utils/skillLabels'

const props = defineProps<{
  skill: AgentSkillSummary
  sourceType?: string | null
}>()

const emit = defineEmits<{
  open: [skill: AgentSkillSummary]
  quickCopy: [skill: AgentSkillSummary]
}>()

const isPublishedPublic = () =>
  props.skill.visibility === 'PUBLIC' && Boolean(props.skill.defaultVersion || props.skill.latestVersionId)
</script>

<template>
  <LiquidGlassCard as="article" source="wallpaper" interactive class="skill-card" @click="emit('open', skill)">
    <header class="skill-card__header">
      <el-icon class="skill-card__mark" aria-hidden="true"><Document /></el-icon>
      <div class="skill-card__identity">
        <h3>
          <button
            type="button"
            class="skill-card__open"
            :aria-label="`查看 ${skill.displayName || skill.name} 详情`"
            @click.stop="emit('open', skill)"
          >
            <span>{{ skill.displayName || skill.name }}</span>
            <el-icon aria-hidden="true"><ArrowRight /></el-icon>
          </button>
        </h3>
        <span class="skill-card__package" :title="`${skill.publisher}/${skill.name}`">
          {{ skill.publisher }}/{{ skill.name }}
        </span>
      </div>
    </header>

    <p class="skill-card__description">{{ skill.description || '尚未填写简介说明，点击进入详情页可在线补充。' }}</p>

    <div class="skill-card__context">
      <span class="skill-card__pill" :title="skillScopeLabel(skill)">{{ skillScopeLabel(skill) }}</span>
      <span class="skill-card__source">{{ skillSourceLabel(sourceType, skill.publisher) }}</span>
      <StatusTag
        v-if="skill.latestVersionStatus"
        :label="skillStatusLabel(skill.latestVersionStatus)"
        :tone="skillStatusTone(skill.latestVersionStatus)"
      />
    </div>

    <footer class="skill-card__footer">
      <dl class="skill-card__versions">
        <div><dt>默认</dt><dd>{{ skill.defaultVersion || '未设置' }}</dd></div>
        <div><dt>最新</dt><dd>{{ skill.latestVersion || '—' }}</dd></div>
      </dl>
      <div class="skill-card__footer-right">
        <span class="skill-card__version-count">{{ skill.versionCount }} 个版本</span>
        <button
          v-if="isPublishedPublic()"
          type="button"
          class="skill-card__copy-link"
          title="复制公开下载直链"
          @click.stop="emit('quickCopy', skill)"
        >
          <el-icon aria-hidden="true"><Link /></el-icon>
          <span>直链</span>
        </button>
      </div>
    </footer>
  </LiquidGlassCard>
</template>

<style scoped lang="scss">
.skill-card {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 13px;
  padding: 18px;
  transition:
    transform var(--motion-duration-fast) var(--motion-easing-standard),
    border-color var(--motion-duration-fast) ease,
    box-shadow var(--motion-duration-fast) ease;

  &:hover {
    transform: translateY(-2px);
    border-color: rgb(var(--brand-primary-rgb) / 0.35);
  }
}

.skill-card__header { display: flex; align-items: flex-start; gap: 10px; }
.skill-card__mark { flex: 0 0 22px; margin-top: 2px; color: var(--brand-on-surface); font-size: 22px; }
.skill-card__identity { flex: 1; min-width: 0; }
.skill-card__identity h3 { margin: 0; font-size: 15px; line-height: 1.45; }

.skill-card__open {
  display: flex;
  width: 100%;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  padding: 0;
  border: 0;
  border-radius: 4px;
  color: var(--text-primary);
  background: transparent;
  font: inherit;
  font-weight: 650;
  text-align: left;
  cursor: pointer;

  > span {
    display: -webkit-box;
    overflow: hidden;
    overflow-wrap: anywhere;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
  }

  > .el-icon {
    flex: 0 0 14px;
    margin-top: 4px;
    color: var(--text-muted);
    font-size: 12px;
  }

  &:focus-visible {
    outline: 2px solid var(--border-focus);
    outline-offset: 5px;
  }
}

.skill-card__package {
  display: block;
  overflow: hidden;
  margin-top: 5px;
  color: var(--text-muted);
  font-family: var(--font-family-mono);
  font-size: 11px;
  letter-spacing: 0.02em;
  opacity: 0.9;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.skill-card__description {
  display: -webkit-box;
  min-height: 44px;
  overflow: hidden;
  margin: 2px 0 0;
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.72;
  letter-spacing: 0.015em;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}

.skill-card__context {
  display: flex;
  min-width: 0;
  align-items: center;
  gap: 8px;
  margin-top: auto;
  font-size: 11px;
}

.skill-card__pill {
  overflow: hidden;
  padding: 2px 7px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--surface-glass-inset);
  color: var(--text-primary);
  font-weight: 500;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.skill-card__source {
  flex: 0 0 auto;
  color: var(--text-muted);
}

.skill-card__context :deep(.status-tag) {
  flex: 0 0 auto;
  margin-left: auto;
  font-size: 11px;
}

.skill-card__footer {
  display: flex;
  min-width: 0;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding-top: 11px;
  border-top: 1px solid var(--border-subtle);
}

.skill-card__versions {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 14px;
  margin: 0;

  > div {
    display: flex;
    align-items: baseline;
    gap: 5px;
  }

  dt {
    color: var(--text-muted);
    font-size: 11px;
  }

  dd {
    margin: 0;
    color: var(--text-primary);
    font-family: var(--font-family-mono);
    font-size: 11px;
    font-weight: 600;
  }
}

.skill-card__footer-right {
  display: inline-flex;
  flex: 0 0 auto;
  align-items: center;
  gap: 8px;
}

.skill-card__version-count {
  color: var(--text-muted);
  font-size: 11px;
}

.skill-card__copy-link {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 3px 8px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--surface-glass-control);
  color: var(--brand-on-surface);
  font-size: 11px;
  font-weight: 500;
  cursor: pointer;

  &:hover {
    border-color: var(--border-focus);
    background: var(--surface-glass-selected);
  }
}

@media (max-width: 390px) {
  .skill-card { padding: 16px; }
  .skill-card__context { flex-wrap: wrap; }
}
</style>
