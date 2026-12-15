<template>
  <div class="setting">
    <div class="copy">
      <strong>{{ title }}</strong>
      <p>{{ help }}</p>
    </div>
    <slot />
  </div>
</template>

<script setup lang="ts">
defineProps<{ title: string; help: string }>()
</script>

<style scoped>
.setting { display:flex; align-items:center; flex-wrap:wrap; gap:12px 28px; padding:17px 0; font-size:14px; }
.setting + .setting { border-top:1px solid var(--border-divider); }
.copy { flex:1 1 240px; }
p { color:var(--text-secondary); margin:5px 0 0; font-size:13px; line-height:1.6; }
</style>
