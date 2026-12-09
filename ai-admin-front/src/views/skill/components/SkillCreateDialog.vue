<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassSelect } from '@/components/common/liquid-glass'
import { authorAgentSkill } from '@/api/skill'
import type { AgentSkillImportResult } from '@/types/skill'
import type { ScanProject } from '@/types/scanProject'
import { buildSkillTemplate } from '../skillInstallGuide'

const props = defineProps<{
  modelValue: boolean
  scanProjects: ScanProject[]
  defaultProjectCode?: string | null
  canImportSharedOrPublic: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  created: [result: AgentSkillImportResult]
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit('update:modelValue', value),
})

const submitting = ref(false)
const form = reactive({
  displayName: '',
  name: '',
  description: '',
  visibility: 'PRIVATE',
  projectCode: '',
  template: 'sop' as 'sop' | 'coding' | 'blank',
  publishImmediately: true,
})

watch(() => props.modelValue, (open) => {
  if (!open) return
  form.displayName = ''
  form.name = ''
  form.description = ''
  form.template = 'sop'
  form.publishImmediately = true
  if (props.defaultProjectCode) {
    form.visibility = 'PROJECT'
    form.projectCode = props.defaultProjectCode
  } else {
    form.visibility = 'PRIVATE'
    form.projectCode = ''
  }
})

function handleVisibilityChange() {
  if (form.visibility !== 'PROJECT') {
    form.projectCode = ''
  } else if (!form.projectCode && props.defaultProjectCode) {
    form.projectCode = props.defaultProjectCode
  }
}

function normalizeSlug() {
  form.name = form.name
    .trim()
    .toLowerCase()
    .replace(/[^a-z0-9-]+/g, '-')
    .replace(/-{2,}/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 64)
}

async function submit() {
  const displayName = form.displayName.trim()
  normalizeSlug()
  if (!displayName) {
    ElMessage.warning('请填写显示名称')
    return
  }
  if (!form.name) {
    ElMessage.warning('请填写英文标准标识（如 erp-inventory-check）')
    return
  }
  if (form.visibility === 'PROJECT' && !form.projectCode) {
    ElMessage.warning('请选择所属项目')
    return
  }
  submitting.value = true
  try {
    const skillMd = buildSkillTemplate(form.template, displayName, form.description)
    const { data } = await authorAgentSkill({
      name: form.name,
      displayName,
      description: form.description.trim() || displayName,
      visibility: form.visibility,
      projectCode: form.visibility === 'PROJECT' ? form.projectCode : undefined,
      skillMd,
      publishImmediately: form.publishImmediately,
    })
    ElMessage.success(data.version.status === 'PUBLISHED'
      ? 'Skill 已创建并发布，正在进入编辑页'
      : 'Skill 草稿已创建，等待审核')
    visible.value = false
    emit('created', data)
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <AppDialog
    v-model="visible"
    title="在线新建 Skill"
    width="min(620px, 94vw)"
    destroy-on-close
  >
    <el-form label-position="top">
      <div class="skill-create-grid">
        <el-form-item label="显示名称" required>
          <LiquidGlassInput
            v-model="form.displayName"
            maxlength="128"
            placeholder="例如：芋道 ERP 库存查询与补货"
          />
        </el-form-item>
        <el-form-item label="标准标识" required>
          <LiquidGlassInput
            v-model="form.name"
            maxlength="64"
            placeholder="小写字母与连字符，如 erp-stock-check"
            @blur="normalizeSlug"
          />
        </el-form-item>
        <el-form-item label="归属范围" required>
          <LiquidGlassSelect v-model="form.visibility" @change="handleVisibilityChange">
            <el-option label="私有（仅自己可见）" value="PRIVATE" />
            <el-option label="项目（本项目员工与 Agent 可用）" value="PROJECT" />
            <el-option label="共享（全平台内部可用）" value="SHARED" :disabled="!canImportSharedOrPublic" />
            <el-option label="公开（支持免登直链安装）" value="PUBLIC" :disabled="!canImportSharedOrPublic" />
          </LiquidGlassSelect>
        </el-form-item>
        <el-form-item v-if="form.visibility === 'PROJECT'" label="所属项目" required>
          <LiquidGlassSelect v-model="form.projectCode" filterable placeholder="选择可访问项目">
            <el-option
              v-for="project in scanProjects"
              :key="project.id"
              :label="`${project.name} / ${project.projectCode || project.id}`"
              :value="project.projectCode"
              :disabled="!project.projectCode"
            />
          </LiquidGlassSelect>
        </el-form-item>
        <el-form-item label="起步模板">
          <LiquidGlassSelect v-model="form.template">
            <el-option label="业务操作 SOP 模板" value="sop" />
            <el-option label="研发接入与规范指南" value="coding" />
            <el-option label="空白 SKILL.md" value="blank" />
          </LiquidGlassSelect>
        </el-form-item>
      </div>

      <el-form-item label="简介说明">
        <el-input
          v-model="form.description"
          type="textarea"
          :rows="2"
          maxlength="1024"
          show-word-limit
          placeholder="一句话写清这个 Skill 解决什么问题、AI 什么时候该用它"
        />
      </el-form-item>

      <div class="skill-create-publish-row">
        <el-checkbox v-model="form.publishImmediately">
          如果当前账号有审核与发布权限，创建后直接发布并设为默认版本
        </el-checkbox>
        <small>无审核发布权限时将自动保存为「待审核」状态；创建后可直接在详情页继续编辑并插入项目业务能力。</small>
      </div>
    </el-form>

    <template #footer>
      <LiquidGlassButton @click="visible = false">取消</LiquidGlassButton>
      <LiquidGlassButton type="primary" :loading="submitting" @click="submit">创建并进入编辑</LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<style scoped lang="scss">
.skill-create-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0 14px;
}

.skill-create-publish-row {
  display: grid;
  gap: 4px;
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);

  small {
    color: var(--text-muted);
    font-size: 12px;
    line-height: 1.5;
  }
}

@media (max-width: 640px) {
  .skill-create-grid {
    grid-template-columns: 1fr;
  }
}
</style>
