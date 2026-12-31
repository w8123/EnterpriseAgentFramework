import { useRouter, type RouteLocationRaw } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useMobileShell } from '@/utils/mobileShell'
import { copyAiCodingText } from '@/utils/aiCodingClipboard'

/** Keep phone readers in the project, and copy only a known desktop route (no session or query carried over). */
export function useDesktopProjectLink() {
  const router = useRouter()
  const mobile = useMobileShell()
  const linkLabel = (title: string) => mobile.value ? '复制' + title + '链接（电脑端）' : title
  async function openDesktop(target: RouteLocationRaw) {
    if (!mobile.value) return router.push(target)
    const link = new URL(router.resolve(target).href, window.location.origin).href
    if ((await copyAiCodingText(link)).copied) ElMessage.success('已复制链接，请在电脑端打开')
    else ElMessage.warning('复制失败，请允许浏览器访问剪贴板后重试。')
  }
  return { mobile, linkLabel, openDesktop }
}
