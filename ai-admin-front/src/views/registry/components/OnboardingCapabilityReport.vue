<script setup lang="ts">
import { Files, FolderOpened } from '@element-plus/icons-vue'
import type { OnboardingModuleReport } from '@/api/projectOnboardingCheckpoint'
import { LiquidGlassButton, LiquidGlassCard } from '@/components/common/liquid-glass'

defineProps<{ modules: OnboardingModuleReport['modules'] }>()
const emit = defineEmits<{ resources: [] }>()
</script>

<template>
  <LiquidGlassCard class="report" source="backdrop" aria-label="AI 改造报告">
    <header class="toolbar">
      <div class="heading">
        <h2>AI 改造报告</h2>
        <span role="status">{{ modules.length }} 个模块</span>
      </div>
      <LiquidGlassButton type="primary" link :icon="Files" data-testid="go-business-resources"
        @click="emit('resources')">前往查看业务资源</LiquidGlassButton>
    </header>
    <div v-if="modules.length" class="table-container">
      <table aria-label="业务模块汇总">
        <thead>
          <tr>
            <th scope="col">业务模块</th>
            <th scope="col">员工可以用 AI 做什么</th>
            <th scope="col">查询</th>
            <th scope="col">写入</th>
            <th scope="col">合计</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(row, index) in modules" :key="index" class="module">
            <th scope="row">
              <span class="module-name"><el-icon aria-hidden="true"><FolderOpened /></el-icon>{{ row.name }}</span>
            </th>
            <td>{{ row.summary || '暂无说明' }}</td>
            <td>{{ row.query }}</td>
            <td>{{ row.write }}</td>
            <td><strong class="total">{{ row.total }}</strong></td>
          </tr>
        </tbody>
      </table>
    </div>
    <p v-else class="empty">本批暂无业务模块。</p>
  </LiquidGlassCard>
</template>

<style scoped lang="scss" src="./onboardingCapabilityReport.scss"></style>
