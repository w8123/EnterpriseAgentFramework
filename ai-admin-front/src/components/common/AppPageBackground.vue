<template>
  <div class="app-page-background" aria-hidden="true" />
</template>

<style scoped lang="scss">
.app-page-background {
  position: absolute;
  inset: 0;
  z-index: 0;
  overflow: hidden;
  pointer-events: none;
  background: var(--surface-page-background);
  background-size: cover;
  background-position: var(--theme-wallpaper-position, center);
  background-repeat: no-repeat;
  box-shadow: inset 0 0 0 1px var(--border-subtle), var(--inner-highlight);
  transition:
    background var(--motion-duration-normal) ease,
    box-shadow var(--motion-duration-normal) ease;
}
</style>
