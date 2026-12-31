<script setup lang="ts">
defineProps<{ name: 'linkup' | 'source' | 'history' | 'tiles' | 'team' | 'bot' | 'flow' | 'index' }>()
</script>

<template>
  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
    <g v-if="name === 'linkup'"><path d="M7 17H5a3 3 0 0 1-3-3v-2a3 3 0 0 1 3-3h1a6 6 0 0 1 12-.5A4.5 4.5 0 0 1 18 17h-1"/><path d="m8.5 14 3.5-3.5 3.5 3.5M12 11v10"/></g>
    <g v-else-if="name === 'source'"><path d="M6.5 8 2 12l4.5 4m11-8 4.5 4-4.5 4M14 4l-4 16"/></g>
    <g v-else-if="name === 'history'"><path d="M3.2 10a9 9 0 1 1 1.4 7M3 4v6h6m3-3v5l3.5 2"/></g>
    <g v-else-if="name === 'tiles'"><rect x="3" y="3" width="7" height="7" rx="1.5"/><rect x="14" y="3" width="7" height="7" rx="1.5"/><rect x="3" y="14" width="7" height="7" rx="1.5"/><rect x="14" y="14" width="7" height="7" rx="1.5"/></g>
    <g v-else-if="name === 'team'"><circle cx="9" cy="8" r="3.6"/><path d="M2 20v-1a6 5 0 0 1 6-5h2a6 5 0 0 1 6 5v1m-1-15.6a3.7 3.7 0 0 1 0 7.2m3 2.7a5.2 5.2 0 0 1 4 5V20"/></g>
    <g v-else-if="name === 'bot'"><rect x="3.5" y="7" width="17" height="13" rx="4"/><path d="M12 7V4M9 12v2m6-2v2M1.5 12v3m21-3v3M10 17h4"/><circle cx="12" cy="3" r="1"/></g>
    <g v-else-if="name === 'flow'"><rect x="3" y="3" width="7" height="6" rx="1.5"/><rect x="14" y="15" width="7" height="6" rx="1.5"/><path d="M10 6h5a3 3 0 0 1 0 6H9a3 3 0 0 0 0 6h5"/></g>
    <g v-else-if="name === 'index'"><ellipse cx="12" cy="5.5" rx="8" ry="3.3"/><path d="M4 5.5v13c0 4.3 16 4.3 16 0v-13M4 12c0 4.3 16 4.3 16 0"/></g>
  </svg>
</template>
