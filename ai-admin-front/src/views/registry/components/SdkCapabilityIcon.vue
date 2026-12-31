<script setup lang="ts">
import type { SdkCapabilityIconName } from '../composables/useSdkAccessCapabilityModules'

defineProps<{ name: SdkCapabilityIconName }>()
</script>

<template>
  <svg
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    stroke-width="1.75"
    stroke-linecap="round"
    stroke-linejoin="round"
    aria-hidden="true"
  >
    <g v-if="name === 'sdk'">
      <rect x="3" y="4" width="18" height="6.5" rx="2" />
      <rect x="3" y="13.5" width="18" height="6.5" rx="2" />
      <circle cx="7" cy="7.25" r="0.9" fill="currentColor" />
      <circle cx="7" cy="16.75" r="0.9" fill="currentColor" />
      <path d="M11 7.25h6M11 16.75h6" />
    </g>
    <g v-else-if="name === 'gateway'">
      <path d="M4 8h13l-3-3m6 11H7l3 3" />
      <circle cx="4" cy="16" r="1.75" />
      <circle cx="20" cy="8" r="1.75" />
    </g>
    <g v-else-if="name === 'identity'">
      <path d="M12 3 5 6v5.5c0 4.6 3 8.3 7 9.5 4-1.2 7-4.9 7-9.5V6l-7-3Z" />
      <circle cx="12" cy="10" r="2.2" />
      <path d="M8.6 15.8a4.2 4.2 0 0 1 6.8 0" />
    </g>
    <g v-else-if="name === 'embed-chat'">
      <path d="M4 6.5A2.5 2.5 0 0 1 6.5 4h11A2.5 2.5 0 0 1 20 6.5v7A2.5 2.5 0 0 1 17.5 16H10l-4.2 3.4c-.5.4-1.8.1-1.8-.7V6.5Z" />
      <path d="M12 7.5v4M10 9.5h4" />
    </g>
    <g v-else-if="name === 'page-bridge'">
      <rect x="3" y="4" width="18" height="15" rx="2.4" />
      <path d="M3 8.5h18M7 12.5h4m-4 3h2.5" />
      <path d="m14.5 12.5 4 1.6-1.7.8-.8 1.7-1.5-4.1Z" />
    </g>
    <g v-else>
      <rect x="3.5" y="3.5" width="7" height="7" rx="1.8" />
      <rect x="13.5" y="3.5" width="7" height="7" rx="1.8" />
      <rect x="3.5" y="13.5" width="7" height="7" rx="1.8" />
      <path d="M17 13.8v6.4M13.8 17h6.4" />
    </g>
  </svg>
</template>
