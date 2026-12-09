<script setup lang="ts">
import { ElIcon, ElMessage } from 'element-plus'
import { Monitor } from '@element-plus/icons-vue'
import { useRoute, useRouter } from 'vue-router'
import { LiquidGlassButton, LiquidGlassCard } from '@/components/common/liquid-glass'

const route = useRoute()
const router = useRouter()

async function copyLink() {
  const url = typeof window !== 'undefined' ? window.location.href : route.fullPath
  try {
    await navigator.clipboard.writeText(url)
    ElMessage.success('已复制页面地址，可发到电脑端打开')
  } catch {
    ElMessage.info(url)
  }
}
</script>

<template>
  <section class="mobile-desktop-gate" data-testid="mobile-desktop-only-gate">
    <LiquidGlassCard class="mobile-desktop-gate__card" source="wallpaper">
      <div class="mobile-desktop-gate__icon" aria-hidden="true">
        <el-icon :size="28"><Monitor /></el-icon>
      </div>
      <h2>此功能仅支持在电脑端操作</h2>
      <p>
        开发者接入编排（项目注册、接口导入、Workflow 画布、Agent 调试）与系统配置未适配手机屏幕。
        请在电脑浏览器打开 ReachAI 完成开发配置；手机端可用于 AI 对话办事、待办审批与运营查看。
      </p>
      <code class="mobile-desktop-gate__path">{{ route.path }}</code>
      <div class="mobile-desktop-gate__actions">
        <LiquidGlassButton type="primary" @click="router.push('/me')">前往手机工作台</LiquidGlassButton>
        <LiquidGlassButton source="wallpaper" @click="router.push('/me/ai-approvals')">查看待办审批</LiquidGlassButton>
        <LiquidGlassButton link @click="copyLink">复制链接到电脑打开</LiquidGlassButton>
      </div>
    </LiquidGlassCard>
  </section>
</template>

<style scoped lang="scss">
.mobile-desktop-gate {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 68vh;
  padding: 20px 16px;
}
.mobile-desktop-gate__card {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  width: min(440px, 100%);
  padding: 28px 20px;
  text-align: center;
}
.mobile-desktop-gate__icon {
  display: grid;
  place-items: center;
  width: 56px;
  height: 56px;
  border-radius: var(--radius-lg);
  color: var(--brand-primary);
  background: var(--surface-elevated);
}
.mobile-desktop-gate__card h2 {
  margin: 0;
  color: var(--text-primary);
  font-size: 18px;
  font-weight: 650;
}
.mobile-desktop-gate__card p {
  margin: 0;
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.65;
}
.mobile-desktop-gate__path {
  max-width: 100%;
  padding: 4px 10px;
  border-radius: var(--radius-sm);
  color: var(--text-muted);
  background: var(--surface-elevated);
  font-size: 12px;
  overflow-wrap: anywhere;
}
.mobile-desktop-gate__actions {
  display: flex;
  flex-direction: column;
  gap: 10px;
  width: 100%;
  margin-top: 6px;
}
</style>
