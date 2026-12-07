<template>
  <AppDrawer
    v-model="open"
    title="Workflow 源码"
    size="54%"
    destroy-on-close
    @closed="$emit('reset')"
  >
    <LiquidGlassNotice
      type="info"
      class="json-source-alert"
      :title="alertTitle"
      source="backdrop"
    />
    <LiquidGlassTabs v-model="activeTab">
      <el-tab-pane label="GraphSpec" name="graph">
        <el-input
          v-model="graphSpecSource"
          type="textarea"
          :autosize="{ minRows: 24 }"
          :disabled="readOnly || applying"
          spellcheck="false"
          class="json-editor"
        />
      </el-tab-pane>
      <el-tab-pane label="Canvas" name="canvas">
        <el-input
          v-model="canvasSource"
          type="textarea"
          :autosize="{ minRows: 24 }"
          :disabled="readOnly || applying"
          spellcheck="false"
          class="json-editor"
        />
      </el-tab-pane>
      <el-tab-pane label="Java SDK (ReachGraph)" name="java">
        <div v-if="javaCodeResult.error" class="java-codegen-error">
          {{ javaCodeResult.error }}
        </div>
        <template v-else-if="javaCodeResult.output">
          <div class="java-codegen-toolbar">
            <span class="java-codegen-meta">
              {{ javaCodeResult.output.className }}.java · Java 8 / Spring Boot Bean
            </span>
            <div class="java-codegen-actions">
              <LiquidGlassButton size="small" @click="copyCode(javaCodeResult.output.javaSource, 'Java ReachGraph 代码')">
                复制定义代码
              </LiquidGlassButton>
              <LiquidGlassButton size="small" @click="copyCode(javaCodeResult.output.clientSnippet, 'ReachWorkflowClient 调用示例')">
                复制调用示例
              </LiquidGlassButton>
              <LiquidGlassButton size="small" type="primary" @click="downloadJavaFile(javaCodeResult.output)">
                下载 .java
              </LiquidGlassButton>
            </div>
          </div>
          <el-input
            :model-value="javaCodeResult.output.javaSource"
            type="textarea"
            readonly
            :autosize="{ minRows: 18, maxRows: 28 }"
            spellcheck="false"
            class="json-editor"
          />
          <div class="java-client-block">
            <div class="java-client-head">业务代码调用示例（ReachWorkflowClient）</div>
            <el-input
              :model-value="javaCodeResult.output.clientSnippet"
              type="textarea"
              readonly
              :autosize="{ minRows: 8, maxRows: 14 }"
              spellcheck="false"
              class="json-editor java-client-editor"
            />
          </div>
        </template>
      </el-tab-pane>
      <el-tab-pane label="Python SDK" name="python">
        <div v-if="pythonCodeResult.error" class="java-codegen-error">
          {{ pythonCodeResult.error }}
        </div>
        <template v-else-if="pythonCodeResult.output">
          <div class="java-codegen-toolbar">
            <span class="java-codegen-meta">
              {{ pythonCodeResult.output.fileName }} · reachai-fastapi (Python 3.10+)
            </span>
            <div class="java-codegen-actions">
              <LiquidGlassButton size="small" @click="copyCode(pythonCodeResult.output.definitionSource, 'Python ReachGraph 代码')">
                复制定义代码
              </LiquidGlassButton>
              <LiquidGlassButton size="small" @click="copyCode(pythonCodeResult.output.clientSnippet, 'Python 调用示例')">
                复制调用示例
              </LiquidGlassButton>
              <LiquidGlassButton size="small" type="primary" @click="downloadTextFile(pythonCodeResult.output.fileName, pythonCodeResult.output.definitionSource, 'text/x-python;charset=utf-8')">
                下载 .py
              </LiquidGlassButton>
            </div>
          </div>
          <el-input
            :model-value="pythonCodeResult.output.definitionSource"
            type="textarea"
            readonly
            :autosize="{ minRows: 16, maxRows: 26 }"
            spellcheck="false"
            class="json-editor"
          />
          <div class="java-client-block">
            <div class="java-client-head">业务代码调用示例（Python ReachWorkflowClient）</div>
            <el-input
              :model-value="pythonCodeResult.output.clientSnippet"
              type="textarea"
              readonly
              :autosize="{ minRows: 8, maxRows: 14 }"
              spellcheck="false"
              class="json-editor java-client-editor"
            />
          </div>
        </template>
      </el-tab-pane>
      <el-tab-pane label="Node.js / TS SDK" name="typescript">
        <div v-if="tsCodeResult.error" class="java-codegen-error">
          {{ tsCodeResult.error }}
        </div>
        <template v-else-if="tsCodeResult.output">
          <div class="java-codegen-toolbar">
            <span class="java-codegen-meta">
              {{ tsCodeResult.output.fileName }} · @reachai/node-sdk (Node 20+)
            </span>
            <div class="java-codegen-actions">
              <LiquidGlassButton size="small" @click="copyCode(tsCodeResult.output.definitionSource, 'TypeScript ReachGraph 代码')">
                复制定义代码
              </LiquidGlassButton>
              <LiquidGlassButton size="small" @click="copyCode(tsCodeResult.output.clientSnippet, 'TypeScript 调用示例')">
                复制调用示例
              </LiquidGlassButton>
              <LiquidGlassButton size="small" type="primary" @click="downloadTextFile(tsCodeResult.output.fileName, tsCodeResult.output.definitionSource, 'text/typescript;charset=utf-8')">
                下载 .ts
              </LiquidGlassButton>
            </div>
          </div>
          <el-input
            :model-value="tsCodeResult.output.definitionSource"
            type="textarea"
            readonly
            :autosize="{ minRows: 16, maxRows: 26 }"
            spellcheck="false"
            class="json-editor"
          />
          <div class="java-client-block">
            <div class="java-client-head">业务代码调用示例（Node.js / TS ReachWorkflowClient）</div>
            <el-input
              :model-value="tsCodeResult.output.clientSnippet"
              type="textarea"
              readonly
              :autosize="{ minRows: 8, maxRows: 14 }"
              spellcheck="false"
              class="json-editor java-client-editor"
            />
          </div>
        </template>
      </el-tab-pane>
    </LiquidGlassTabs>
    <template #footer>
      <div class="json-source-footer">
        <span v-if="activeTab === 'java'">Java 代码根据当前 GraphSpec 实时生成，可直接放入业务工程通过 SDK 同步。</span>
        <span v-else-if="activeTab === 'python'">Python 代码基于 reachai_fastapi.ReachGraph 与 ReachWorkflowClient 实时生成。</span>
        <span v-else-if="activeTab === 'typescript'">TypeScript 代码基于 @reachai/node-sdk 的 ReachGraph 与 ReachWorkflowClient 实时生成。</span>
        <span v-else>{{ changed ? '源码有尚未应用的修改' : '源码与当前画布一致' }}</span>
        <div>
          <template v-if="activeTab === 'java' && javaCodeResult.output">
            <LiquidGlassButton @click="copyCode(javaCodeResult.output.javaSource, 'Java ReachGraph 代码')">
              复制 Java 代码
            </LiquidGlassButton>
            <LiquidGlassButton type="primary" @click="downloadJavaFile(javaCodeResult.output)">
              下载 .java 文件
            </LiquidGlassButton>
          </template>
          <template v-else-if="activeTab === 'python' && pythonCodeResult.output">
            <LiquidGlassButton @click="copyCode(pythonCodeResult.output.definitionSource, 'Python ReachGraph 代码')">
              复制 Python 代码
            </LiquidGlassButton>
            <LiquidGlassButton type="primary" @click="downloadTextFile(pythonCodeResult.output.fileName, pythonCodeResult.output.definitionSource, 'text/x-python;charset=utf-8')">
              下载 .py 文件
            </LiquidGlassButton>
          </template>
          <template v-else-if="activeTab === 'typescript' && tsCodeResult.output">
            <LiquidGlassButton @click="copyCode(tsCodeResult.output.definitionSource, 'TypeScript ReachGraph 代码')">
              复制 TS 代码
            </LiquidGlassButton>
            <LiquidGlassButton type="primary" @click="downloadTextFile(tsCodeResult.output.fileName, tsCodeResult.output.definitionSource, 'text/typescript;charset=utf-8')">
              下载 .ts 文件
            </LiquidGlassButton>
          </template>
          <template v-else>
            <LiquidGlassButton @click="$emit('reset')">重置</LiquidGlassButton>
            <LiquidGlassButton
              type="primary"
              :loading="applying"
              :disabled="readOnly || !changed"
              @click="$emit('apply')"
            >
              校验并应用
            </LiquidGlassButton>
          </template>
        </div>
      </div>
    </template>
  </AppDrawer>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { ElMessage } from 'element-plus'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton, LiquidGlassNotice, LiquidGlassTabs } from '@/components/common/liquid-glass'
import { generateJavaReachGraphCode, type JavaWorkflowCodegenResult } from '@/utils/workflowJavaCodegen'
import {
  generatePythonReachGraphCode,
  generateTypeScriptReachGraphCode,
  type PolyglotCodegenResult,
} from '@/utils/workflowPolyglotCodegen'

const props = defineProps<{
  readOnly: boolean
  applying: boolean
  changed: boolean
  workflowCode?: string | null
  workflowName?: string | null
  workflowDescription?: string | null
  defaultModelInstanceId?: string | null
}>()

defineEmits<{
  (event: 'reset'): void
  (event: 'apply'): void
}>()

const open = defineModel<boolean>('open', { required: true })
const activeTab = defineModel<string>('activeTab', { required: true })
const graphSpecSource = defineModel<string>('graphSpecSource', { required: true })
const canvasSource = defineModel<string>('canvasSource', { required: true })

const alertTitle = computed(() => {
  if (activeTab.value === 'java') {
    return '双向协同：将当前可视化编排的 GraphSpec 实时导出为 Java 8 ReachGraph DSL 与 ReachWorkflowClient 业务调用代码。'
  }
  if (activeTab.value === 'python') {
    return '双向协同：将当前 GraphSpec 实时导出为 Python reachai_fastapi.ReachGraph 定义与异步 ReachWorkflowClient 调用代码。'
  }
  if (activeTab.value === 'typescript') {
    return '双向协同：将当前 GraphSpec 实时导出为 Node.js / TypeScript (@reachai/node-sdk) 定义与 ReachWorkflowClient 调用代码。'
  }
  return 'GraphSpec 是运行语义；Canvas 只保存布局。修改不会立即影响画布，点击“校验并应用”后才会进入当前工作副本。'
})

const javaCodeResult = computed<{ output: JavaWorkflowCodegenResult | null; error: string }>(() => {
  if (!open.value || activeTab.value !== 'java') {
    return { output: null, error: '' }
  }
  try {
    return {
      output: generateJavaReachGraphCode({
        code: props.workflowCode,
        name: props.workflowName,
        description: props.workflowDescription,
        defaultModelInstanceId: props.defaultModelInstanceId,
        graphSpec: graphSpecSource.value,
      }),
      error: '',
    }
  } catch (err) {
    return {
      output: null,
      error: err instanceof Error ? err.message : '无法生成 Java 代码',
    }
  }
})

const pythonCodeResult = computed<{ output: PolyglotCodegenResult | null; error: string }>(() => {
  if (!open.value || activeTab.value !== 'python') {
    return { output: null, error: '' }
  }
  try {
    return {
      output: generatePythonReachGraphCode({
        code: props.workflowCode,
        name: props.workflowName,
        description: props.workflowDescription,
        defaultModelInstanceId: props.defaultModelInstanceId,
        graphSpec: graphSpecSource.value,
      }),
      error: '',
    }
  } catch (err) {
    return {
      output: null,
      error: err instanceof Error ? err.message : '无法生成 Python 代码',
    }
  }
})

const tsCodeResult = computed<{ output: PolyglotCodegenResult | null; error: string }>(() => {
  if (!open.value || activeTab.value !== 'typescript') {
    return { output: null, error: '' }
  }
  try {
    return {
      output: generateTypeScriptReachGraphCode({
        code: props.workflowCode,
        name: props.workflowName,
        description: props.workflowDescription,
        defaultModelInstanceId: props.defaultModelInstanceId,
        graphSpec: graphSpecSource.value,
      }),
      error: '',
    }
  } catch (err) {
    return {
      output: null,
      error: err instanceof Error ? err.message : '无法生成 TypeScript 代码',
    }
  }
})

async function copyCode(text: string, label: string) {
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success(`已复制${label}`)
  } catch {
    ElMessage.warning('当前浏览器环境不支持自动复制，请手动选择复制')
  }
}

function downloadTextFile(fileName: string, content: string, mime: string) {
  const blob = new Blob([content], { type: mime })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = fileName
  document.body.appendChild(link)
  link.click()
  link.remove()
  URL.revokeObjectURL(url)
}

function downloadJavaFile(result: JavaWorkflowCodegenResult) {
  downloadTextFile(`${result.className}.java`, result.javaSource, 'text/x-java-source;charset=utf-8')
}
</script>

<style scoped lang="scss">
.json-editor :deep(textarea) {
  min-height: 540px !important;
  font-family: Consolas, Monaco, 'Courier New', monospace;
  font-size: 12px;
  line-height: 1.55;
}

.java-client-editor :deep(textarea) {
  min-height: 200px !important;
}

.json-source-alert {
  margin-bottom: 12px;
}

.java-codegen-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;
}

.java-codegen-meta {
  color: var(--el-text-color-secondary);
  font-family: Consolas, Monaco, 'Courier New', monospace;
  font-size: 12px;
}

.java-codegen-actions {
  display: flex;
  gap: 8px;
}

.java-client-block {
  margin-top: 14px;
}

.java-client-head {
  margin-bottom: 6px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  font-weight: 600;
}

.java-codegen-error {
  padding: 14px;
  border-radius: 10px;
  background: color-mix(in srgb, var(--el-color-danger) 10%, transparent);
  color: var(--el-color-danger);
  font-size: 13px;
}

.json-source-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.json-source-footer > div {
  display: flex;
  gap: 8px;
}
</style>
