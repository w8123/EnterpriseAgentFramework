<template>
  <WorkbenchPanel v-show="activeConfigSection === 'middleware'" id="agent-config-middleware"
    title="钩子与安全护栏" density="compact">
    <template #actions>
      <el-button @click="advancedSettingsVisible = true">高级运行设置</el-button>
    </template>
    <section class="middleware-card">
      <header class="middleware-card__head">
        <div>
          <strong>生命周期钩子与安全护栏（Middleware）</strong>
          <p>在模型规划前注入上下文、收敛工具或调用只读前置业务方法；在回答生成后自动脱敏 PII 或阻断违规输出。</p>
        </div>
      </header>
      <div class="form-grid two">
        <el-form-item label="回答自动脱敏（PII Redaction）" class="wide">
          <el-select
            v-model="middlewareForm.redactPii"
            multiple
            clearable
            placeholder="选择需要自动掩码脱敏的敏感信息类型"
            @change="syncAgentP1ToEntryConfig"
          >
            <el-option
              v-for="item in BUILTIN_PII_OPTIONS"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </el-form-item>

        <el-form-item label="输出阻断关键词（回车添加）">
          <el-select
            v-model="middlewareForm.blockedKeywords"
            multiple
            filterable
            allow-create
            default-first-option
            clearable
            placeholder="输入禁止出现在最终回答中的词"
            @change="syncAgentP1ToEntryConfig"
          />
        </el-form-item>

        <el-form-item label="输出阻断正则（回车添加）">
          <el-select
            v-model="middlewareForm.blockedRegexes"
            multiple
            filterable
            allow-create
            default-first-option
            clearable
            placeholder="输入拦截正则表达式"
            @change="syncAgentP1ToEntryConfig"
          />
        </el-form-item>

        <el-form-item label="触发阻断时的替代回复" class="wide">
          <el-input
            v-model="middlewareForm.blockMessage"
            placeholder="选填，例如：抱歉，当前回答涉及受保护内容，已按安全策略拦截。"
            @change="syncAgentP1ToEntryConfig"
          />
        </el-form-item>

        <el-form-item label="动态上下文提示词补充（beforeModel）" class="wide">
          <el-input
            v-model="middlewareForm.contextPromptTemplate"
            type="textarea"
            :rows="2"
            placeholder="支持 {{ userId }} / {{ tenantId }} / {{ projectCode }} 占位符，在主提示词后附加动态约束"
            @change="syncAgentP1ToEntryConfig"
          />
        </el-form-item>

        <el-form-item label="禁用工具列表（deniedTools）" class="wide">
          <el-select
            v-model="middlewareForm.deniedTools"
            multiple
            filterable
            allow-create
            default-first-option
            clearable
            placeholder="输入临时禁用的工具或 Workflow 编码"
            @change="syncAgentP1ToEntryConfig"
          />
        </el-form-item>

        <el-form-item label="前置只读钩子（@ReachCapability）">
          <el-input
            v-model="middlewareForm.beforeModelCapability"
            placeholder="同项目只读方法编码，可选"
            @change="syncAgentP1ToEntryConfig"
          />
        </el-form-item>

        <el-form-item label="后置只读复核钩子（@ReachCapability）">
          <el-input
            v-model="middlewareForm.afterModelCapability"
            placeholder="同项目只读方法编码，可选"
            @change="syncAgentP1ToEntryConfig"
          />
        </el-form-item>
      </div>
    </section>

  </WorkbenchPanel>
</template>

<script setup lang="ts">
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import { BUILTIN_PII_OPTIONS } from './agentP1Config'
import { useAgentEditorContext } from './useAgentEditor'

const { activeConfigSection, advancedSettingsVisible, middlewareForm, syncAgentP1ToEntryConfig } = useAgentEditorContext()
</script>

<style scoped lang="scss">
.form-grid { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:0 20px; }
.wide { grid-column:1/-1; }
.middleware-card__head p { color:var(--text-secondary); margin:6px 0 18px; }
@container editor (max-width:720px) { .form-grid { grid-template-columns:1fr; } }
</style>
