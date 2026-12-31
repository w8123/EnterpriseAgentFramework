<script setup lang="ts">
import { ref } from 'vue'
import ResourceAccessDialog from './ResourceAccessDialog.vue'
import type { ResourceKind } from '@/auth/independentResources'

defineProps<{ resourceType?: ResourceKind; id?: string | number; name?: string }>()
const open = ref(false)
</script>

<template>
  <el-button link type="primary" @click.stop="open = true">{{ id ? '授权' : '资源授权' }}</el-button>
  <ResourceAccessDialog v-if="open" :kind="resourceType" :resource-id="id" :name="name" @close="open = false" />
</template>
