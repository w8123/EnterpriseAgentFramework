<script setup lang="ts">
import { computed, ref } from 'vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { draftCase, type DraftCase, type RehearsalGuide } from '../approvalRehearsal'

const props = defineProps<{ guide: RehearsalGuide }>()
const cases = defineModel<DraftCase[]>({ required: true })
const current = ref(0)
const row = computed(() => cases.value[current.value])
const fields = computed(() => props.guide.fields.filter(f => f.name !== 'question'))
function add() {
  let n = cases.value.length + 1
  while (cases.value.some(c => c.key === 'case-' + n)) n++
  cases.value.push(draftCase(props.guide, 'case-' + n))
  current.value = cases.value.length - 1
}
</script>

<template>
  <section v-if="row" class="cases" aria-label="演练用例">
    <nav aria-label="选择演练用例">
      <LiquidGlassButton v-for="(c, i) in cases" :key="i" size="small" :type="i === current ? 'primary' : 'default'"
        :aria-current="i === current ? 'true' : undefined" @click="current = i">{{ c.key || '未命名' }}{{ c.enabled ? '' : '（停用）' }}</LiquidGlassButton>
      <LiquidGlassButton size="small" link @click="add">＋ 添加用例</LiquidGlassButton>
      <el-checkbox v-model="row.enabled">启用此用例</el-checkbox>
    </nav>
    <div class="pair">
      <el-form-item label="用例名称"><el-input v-model="row.key" aria-label="用例名称" /></el-form-item>
      <el-form-item label="员工问题 · question"><el-input v-model="row.question" aria-label="员工问题" placeholder="填写脱敏后的请求" /></el-form-item>
    </div>
    <el-form-item v-if="fields.length || row.input !== '{}'" label="其他流程输入 · params 中的业务字段（JSON 对象）">
      <div class="hints"><span v-for="field in fields" :key="field.name">{{ field.name }} · {{ field.type }}{{ field.required ? '（必填）' : '' }}</span></div>
      <el-input v-model="row.input" aria-label="其他流程输入" type="textarea" :autosize="{ minRows: 2, maxRows: 8 }" />
    </el-form-item>
    <div v-for="(tool, i) in row.tools" :key="tool.id" class="node">
      <strong>{{ guide.tools[i].name || guide.tools[i].qualifiedName }}</strong>
      <code>{{ tool.id }} · {{ guide.tools[i].qualifiedName }}</code>
      <p v-if="guide.tools[i].http">按实际映射后的参数填写。使用扁平键 pathParams.*、queryParams.*、body.*，例如 {"pathParams.id":"A","body.amount":0}。可选字段可省略或显式填 null。</p>
      <div class="hints">
        <span v-if="!guide.tools[i].inputFields.length">此工具无需参数，演练将核对空对象 {}</span>
        <span v-for="name in guide.tools[i].inputFields" :key="name">{{ name }} ← {{ guide.tools[i].mapping[name] ?? '请核对来源' }}</span>
      </div>
      <div class="pair">
        <el-form-item label="预期入参 · JSON 对象">
          <el-input v-model="tool.input" :aria-label="tool.id + ' 预期入参'" type="textarea"
            :readonly="!guide.tools[i].inputFields.length" :autosize="{ minRows: 2, maxRows: 8 }" />
        </el-form-item>
        <el-form-item>
          <template #label><span>模拟回执</span> <el-checkbox v-model="tool.json" size="small">使用 JSON</el-checkbox></template>
          <el-input v-model="tool.output" :aria-label="tool.id + ' 模拟回执'" type="textarea" :autosize="{ minRows: 2, maxRows: 8 }"
            :placeholder="tool.json ? '输入非空 JSON，例如 {&quot;orderId&quot;:&quot;SIM-001&quot;}' : '填写演练用的业务结果，例如「演练单号 SIM-001」'" />
        </el-form-item>
      </div>
    </div>
    <div class="node">
      <el-form-item label="全部批准后的准确回复">
        <code v-if="guide.answer" class="template">回复模板　{{ guide.answer }}</code>
        <el-input v-model="row.answer" aria-label="全部批准后的准确回复" type="textarea"
          :autosize="{ minRows: 2, maxRows: 8 }" placeholder="将模拟回执代入模板，保留换行，填写员工应看到的完整回复" />
      </el-form-item>
      <el-form-item v-for="(approval, i) in row.approvals" :key="approval.id"
        :label="(guide.approvals[i].name || approval.id) + ' · 拒绝后的准确回复'">
        <code class="template">{{ approval.id }}　{{ guide.approvals[i].template }}</code>
        <el-input v-model="approval.answer" :aria-label="approval.id + ' 拒绝后的准确回复'" type="textarea"
          :autosize="{ minRows: 1, maxRows: 8 }" placeholder="如已执行过前序步骤，请同时核对其回执" />
      </el-form-item>
    </div>
    <p>每个工具还会单独模拟一次失败，检查流程能否及时停止，无需另建负例。</p>
  </section>
</template>

<style scoped>
.cases { min-width: 0; overflow-wrap: anywhere; }
nav, .hints { display: flex; flex-wrap: wrap; gap: 4px 16px; align-items: center; margin-bottom: 8px; }
nav :deep(button) { max-width: 100%; overflow: hidden; }
nav :deep(.el-checkbox) { margin-inline-start: auto; }
.pair { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 16px; }
.node { border-top: 1px solid var(--border-divider); padding-top: 16px; }
.node strong { margin-inline-end: 12px; }
.hints, .template, p { font-size: 12px; line-height: 1.6; color: var(--text-secondary); }
.hints { margin-block: 4px 10px; }
code { font: 12px/1.55 var(--font-family-mono); color: var(--brand-on-surface); }
.template { white-space: pre-wrap; margin-bottom: 6px; }
:deep(.el-form-item__label) { display: flex; align-items: center; gap: 12px; }
@media (max-width: 640px) { .pair { grid-template-columns: minmax(0, 1fr); } }
</style>
