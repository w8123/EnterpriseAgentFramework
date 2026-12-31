<script setup lang="ts">
import type { OnboardingModuleCard } from '@/api/projectOnboardingCheckpoint'
import { isPageLit } from './onboardingPageStatus'
import ModuleBadge from './OnboardingModuleBadge.vue'

defineProps<{
  mod: OnboardingModuleCard
  summaryOnly?: boolean
  selectable: boolean
  selected: boolean
  recommended?: boolean
  muted?: boolean
  risk?: boolean
  unconnected: boolean
  badge: { label: string; tone: string }
}>()
const emit = defineEmits<{ toggle: []; detail: [] }>()
</script>

<template>
  <article
    role="listitem" class="module-card"
    :class="{ 'is-selectable': selectable, 'is-selected': selected, 'has-risk': risk, 'is-muted': muted }"
    :data-testid="`module-card-${mod.moduleKey}`"
  >
    <div class="module-card__top">
      <div class="module-card__title-row">
        <button v-if="selectable" type="button" class="module-card__check" :class="{ 'is-checked': selected }"
          :aria-pressed="selected" :aria-label="`选择${mod.moduleName}`" @click="emit('toggle')">
          <span aria-hidden="true">{{ selected ? '✓' : '' }}</span>
        </button>
        <h4>{{ mod.moduleName }}</h4>
        <span v-if="recommended" class="module-card__recommend-tag">推荐首批</span>
      </div>
      <div class="module-card__actions">
        <ModuleBadge :badge="badge" />
        <button v-if="!summaryOnly" type="button" class="module-card__detail-btn" :aria-label="`查看${mod.moduleName}详情`" @click="emit('detail')">
          详情
        </button>
      </div>
    </div>
    <div class="module-card__counts">
      <span>页面 <strong>{{ mod.pageCount ?? mod.pages?.length ?? 0 }}</strong></span>
      <span class="module-card__dot" aria-hidden="true">·</span>
      <span>接口 <strong>{{ mod.capabilityCount ?? mod.capabilities?.length ?? 0 }}</strong></span>
      <span v-if="mod.summary" class="module-card__summary">· {{ mod.summary }}</span>
    </div>

    <div v-if="!summaryOnly && mod.pages?.length" class="module-card__chips">
      <span
        v-for="page in mod.pages.slice(0, 4)"
        :key="page.pageKey"
        class="module-chip"
        :data-ready="isPageLit(mod, page)"
        :data-unonboarded="!isPageLit(mod, page) && unconnected"
        :title="!isPageLit(mod, page) && unconnected ? '该页面未接入（仅扫描建档）' : undefined"
      >
        <i v-if="isPageLit(mod, page)" aria-hidden="true">✓</i>
        <em v-else-if="!isPageLit(mod, page) && unconnected" class="module-chip__unonboarded">未接入</em>
        {{ page.title }}
      </span>
      <span v-if="mod.pages.length > 4" class="module-chip">
        +{{ mod.pages.length - 4 }}
      </span>
    </div>
  </article>
</template>

<style scoped lang="scss">
.module-card {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px 16px;
  border-radius: var(--radius-lg);
  background: var(--surface-glass-inset);
  border: 1px solid var(--border-subtle);
  box-shadow: var(--shadow-glass-inset);
  transition: border-color var(--motion-duration-fast) var(--motion-easing-standard),
    background var(--motion-duration-fast) var(--motion-easing-standard),
    transform var(--motion-duration-fast) var(--motion-easing-standard);

  &.is-selectable {
    cursor: pointer;

    &:hover {
      border-color: var(--border-focus);
    }

    &:has(.module-card__check:focus-visible) {
      box-shadow: var(--focus-ring);
    }
  }

  &.is-selected {
    background: var(--surface-glass-selected);
    border-color: var(--border-focus);
  }

  &.is-muted {
    opacity: 0.58;
  }

  &.has-risk {
    border-color: var(--status-warning);
  }
}

.module-card__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.module-card__title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;

  h4 {
    margin: 0;
    font-size: 15px;
    font-weight: 600;
    color: var(--text-primary);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
}

.module-card__check {
  cursor: pointer;
  padding: 0;
  flex: none;
  &::after { content: ''; position: absolute; inset: 0; }

  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  border-radius: var(--radius-sm);
  border: 1.5px solid var(--border-readable);
  background: var(--surface-glass-control);
  font-size: 12px;
  font-weight: 700;
  color: var(--text-on-brand);
  flex-shrink: 0;

  &.is-checked {
    border-color: var(--brand-primary);
    background: var(--brand-primary);
  }
}

.module-card__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.module-card__detail-btn {
  position: relative;
  padding: 2px 6px;
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  font-size: 12px;
  color: var(--text-link);
  cursor: pointer;

  &:hover {
    background: var(--surface-hover);
  }

  &:focus-visible {
    outline: none;
    box-shadow: var(--focus-ring);
  }
}

.module-card__counts {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  font-size: 12px;
  color: var(--text-secondary);

  strong {
    color: var(--text-primary);
  }
}

.module-card__summary {
  color: var(--text-muted);
}

.module-card__chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.module-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 9px;
  border-radius: var(--radius-pill);
  font-size: 12px;
  background: var(--surface-hover);
  color: var(--text-secondary);

  i {
    font-style: normal;
    font-weight: 700;
  }

  &[data-ready='true'] {
    background: var(--status-success-soft);
    color: var(--status-success);
  }

  &[data-unonboarded='true'] {
    background: var(--surface-glass-inset);
    color: var(--text-muted);
    border: 1px dashed var(--border-subtle);
  }
}

.module-chip__unonboarded {
  font-style: normal;
  font-size: 11px;
  font-weight: 600;
  color: var(--text-muted);
}

.module-card__recommend-tag {
  padding: 1px 6px;
  border-radius: var(--radius-pill);
  font-size: 11px;
  font-weight: 600;
  background: var(--surface-reading-current);
  color: var(--brand-on-surface);
  white-space: nowrap;
  flex-shrink: 0;
}

@container sdk-access (max-width: 540px) {
  .module-card__top, .module-card__title-row, .module-card__actions { flex-wrap: wrap; }
}
</style>
