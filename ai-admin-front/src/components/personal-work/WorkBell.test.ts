import { expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { defineComponent } from 'vue'
import WorkBell from './WorkBell.vue'

vi.mock('vue-router', () => ({ useRoute: () => ({ path:'/me', fullPath:'/me' }) }))
vi.mock('@/store/personalWork', () => ({ usePersonalWork: () => ({ refresh:vi.fn() }) }))
vi.mock('./WorkRows.vue', () => ({default:{ template:'<div/>' }}))
vi.mock('./WorkTabs.vue', () => ({default:{ template:'<div/>' }}))

it('moves focus into the opened panel and restores it on Escape', async () => {
  const popover = defineComponent({
    props:['visible','popperOptions'], emits:['update:visible','after-enter'],
    template:'<div><slot name="reference"/><slot v-if="visible"/></div>',
  })
  const w = mount(WorkBell, {attachTo:document.body,global:{stubs:{ElPopover:popover,RouterLink:true}}})
  try {
    const trigger = w.get('button.work-bell')
    const popup = w.getComponent(popover)
    // The desktop shell can still be narrow enough to clip the right side of the popup.
    expect(popup.props('popperOptions')).toMatchObject({
      strategy: 'fixed',
      modifiers: expect.arrayContaining([
        expect.objectContaining({ name: 'preventOverflow', options: { padding: 12, altAxis: true, tether: false } }),
      ]),
    })
    popup.vm.$emit('update:visible', true)
    await w.vm.$nextTick()
    popup.vm.$emit('after-enter')
    expect(document.activeElement).toBe(w.get('[aria-label="关闭消息与待办"]').element)
    await w.get('[role=dialog]').trigger('keydown.esc')
    expect(trigger.attributes('aria-expanded')).toBe('false')
    expect(document.activeElement).toBe(trigger.element)
  } finally { w.unmount() }
})
