<template>
  <div class="llm-schema-tree" :class="{ 'is-nested': depth > 0 }">
    <div v-for="(field, index) in fields" :key="index" class="llm-schema-item">
      <div class="llm-schema-row-grid">
        <el-input
          v-model="field.name"
          size="small"
          placeholder="字段名"
          :aria-label="depth === 0 ? '输出字段名' : '嵌套字段名'"
        />
        <el-select
          v-model="field.type"
          size="small"
          :aria-label="depth === 0 ? '输出字段类型' : '嵌套字段类型'"
          @change="handleTypeChange(field)"
        >
          <el-option
            v-for="type in SCHEMA_TYPES"
            :key="type"
            :label="type"
            :value="type"
          />
        </el-select>
        <el-checkbox v-model="field.required" size="small">必填</el-checkbox>
        <el-button
          text
          size="small"
          type="danger"
          :disabled="disabled"
          @click="fields.splice(index, 1)"
        >
          删除
        </el-button>
      </div>

      <div class="llm-schema-meta-row">
        <el-input
          v-model="field.description"
          size="small"
          placeholder="字段说明（帮助模型准确生成）"
        />
        <el-input
          v-if="field.type !== 'object' && field.type !== 'array'"
          v-model="field.defaultValue"
          size="small"
          placeholder="默认值（可选）"
          class="llm-schema-default"
        />
      </div>

      <!-- Nested object properties -->
      <div v-if="field.type === 'object' && depth < MAX_DEPTH" class="llm-schema-children">
        <div class="llm-schema-children-head">
          <span>子属性（object）</span>
          <el-button
            size="small"
            text
            :icon="Plus"
            :disabled="disabled"
            @click="addChildProperty(field)"
          >
            添加子字段
          </el-button>
        </div>
        <LlmSchemaFieldTree
          v-if="field.properties?.length"
          :fields="field.properties"
          :depth="depth + 1"
          :disabled="disabled"
        />
        <p v-else class="llm-schema-children-empty">未声明子属性时允许任意对象结构</p>
      </div>

      <!-- Array item type + item object properties -->
      <div v-if="field.type === 'array'" class="llm-schema-children">
        <div class="llm-schema-children-head">
          <span>数组元素类型</span>
          <div class="llm-schema-array-controls">
            <el-select
              v-model="field.itemType"
              size="small"
              clearable
              placeholder="任意"
              aria-label="数组元素类型"
              class="llm-schema-item-type"
              @change="handleArrayItemTypeChange(field)"
            >
              <el-option
                v-for="type in SCHEMA_TYPES"
                :key="type"
                :label="type"
                :value="type"
              />
            </el-select>
            <el-button
              v-if="field.itemType === 'object' && depth < MAX_DEPTH"
              size="small"
              text
              :icon="Plus"
              :disabled="disabled"
              @click="addArrayItemProperty(field)"
            >
              添加元素属性
            </el-button>
          </div>
        </div>
        <LlmSchemaFieldTree
          v-if="field.itemType === 'object' && depth < MAX_DEPTH && field.itemProperties?.length"
          :fields="field.itemProperties"
          :depth="depth + 1"
          :disabled="disabled"
        />
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { Plus } from '@element-plus/icons-vue'
import type { FieldType, StudioFieldSchema } from '@/types/studio'

defineOptions({ name: 'LlmSchemaFieldTree' })

withDefaults(defineProps<{
  fields: StudioFieldSchema[]
  depth?: number
  disabled?: boolean
}>(), {
  depth: 0,
  disabled: false,
})

const MAX_DEPTH = 4
const SCHEMA_TYPES: FieldType[] = ['string', 'number', 'integer', 'boolean', 'object', 'array']

function handleTypeChange(field: StudioFieldSchema) {
  if (field.type === 'object' || field.type === 'array') delete field.defaultValue
  if (field.type === 'object') {
    field.properties ||= []
    delete field.itemType
    delete field.itemProperties
  } else if (field.type === 'array') {
    field.itemType ||= 'string'
    delete field.properties
  } else {
    delete field.properties
    delete field.itemType
    delete field.itemProperties
  }
}

function handleArrayItemTypeChange(field: StudioFieldSchema) {
  if (field.itemType === 'object') {
    field.itemProperties ||= []
  } else {
    delete field.itemProperties
  }
}

function addChildProperty(field: StudioFieldSchema) {
  field.properties ||= []
  field.properties.push({ name: '', type: 'string', required: false, description: '' })
}

function addArrayItemProperty(field: StudioFieldSchema) {
  field.itemProperties ||= []
  field.itemProperties.push({ name: '', type: 'string', required: false, description: '' })
}
</script>

<style scoped lang="scss">
.llm-schema-tree {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.llm-schema-tree.is-nested {
  padding-left: 10px;
  border-left: 2px solid color-mix(in srgb, var(--brand-primary) 28%, var(--border-divider));
}

.llm-schema-item {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 8px 10px;
  border: 1px solid var(--border-subtle);
  border-radius: 8px;
  background: var(--surface-solid-control);
}

.llm-schema-row-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 96px auto auto;
  align-items: center;
  gap: 6px;
}

.llm-schema-meta-row {
  display: flex;
  gap: 6px;
}

.llm-schema-default {
  width: 118px;
  flex-shrink: 0;
}

.llm-schema-children {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-top: 2px;
  padding-top: 6px;
  border-top: 1px dashed var(--border-divider);
}

.llm-schema-children-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  color: var(--text-muted);
  font-size: 11px;
}

.llm-schema-array-controls {
  display: flex;
  align-items: center;
  gap: 6px;
}

.llm-schema-item-type {
  width: 96px;
}

.llm-schema-children-empty {
  margin: 0;
  color: var(--text-muted);
  font-size: 11px;
}
</style>
