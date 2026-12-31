# Angular 页面接入嵌入对话

> 验证情况：按 SDK 契约编写，尚未在真实 Angular 项目验证；页面动作可参考 reachai-onboarding Skill 的 references/angular-page-action.md。

## 适用范围

Angular 15+。SDK 自带运行时，不需要装 Vue。

## 准备

1. 后端已接好 ReachAI SDK，并提供**嵌入换票接口**：Java Starter 默认 `POST /reachai/embed/token`（经网关时常见为 `/api/reachai/embed-token`），C# / Python / Node / Go SDK 默认 `POST /reachai/embed/token`。这个接口必须处在业务系统正常登录保护之下，浏览器只拿短期 Embed Token，**不持有项目密钥**。
2. 选定已发布的智能体，用 `reachai_embed_readiness` 传入 `projectCode`、`agentId` 和实际前端 `origin`（协议、域名、端口，例如 `https://erp.example.com`）。凭据或白名单有误时到「Agent → 嵌入」核对授权。换票与初始化使用同一获准标识，不能随意互换 Agent ID 和 keySlug。
3. 取得浏览器 SDK `@reachai/embed-chat`：读取项目接入清单（onboarding manifest）的 `sdkArtifacts`，用 reachai-onboarding Skill 里的 `scripts/install-embed-chat.mjs` 安装到业务仓库的 `vendor/reachai/`，它会校验 SHA-256。不要猜 npm 源，也不要从 ReachAI 的其他路径下载。

ReachAI 地址：`{{reachaiUrl}}`（如果和你连接 MCP 用的地址不同，以 MCP 地址为准）。项目编码：`{{projectCode}}`。

## 步骤

1. 在 `angular.json` 的 `styles` 里加入 `node_modules/@reachai/embed-chat/style.css`（或在全局样式里 `@import`）。
2. 在登录后的外壳组件里创建，并在 Zone 外运行，避免频繁触发变更检测：

```ts
import { AfterViewInit, Component, ElementRef, NgZone, OnDestroy, ViewChild } from '@angular/core'
import { createEafChat, type EafChatClient } from '@reachai/embed-chat'

const agentId = '替换为 Agent ID'

@Component({ selector: 'app-reachai-chat', standalone: true, template: '<div #mount></div>' })
export class ReachAiChatComponent implements AfterViewInit, OnDestroy {
  @ViewChild('mount', { static: true }) mount!: ElementRef<HTMLElement>
  private chat?: EafChatClient
  constructor(private zone: NgZone) {}

  ngAfterViewInit() {
    this.zone.runOutsideAngular(async () => {
      this.chat = await createEafChat({
        mount: this.mount.nativeElement,
        agentId,
        apiBase: '{{reachaiUrl}}',
        position: 'bottom-right',
        tokenProvider: reachAiToken,   // 见下方函数，可改成注入 HttpClient 的版本
      })
    })
  }

  ngOnDestroy() { this.chat?.destroy() }
}

async function reachAiToken(context) {
  const response = await fetch('/reachai/embed/token', {   // 换成你的换票接口
    method: 'POST',
    credentials: 'include',
    signal: context?.signal,
    headers: { 'Content-Type': 'application/json' },        // 业务系统要求的 CSRF 头也加在这里
    body: JSON.stringify({
      agentId,
      pageKey: context?.pageKey,
      pageInstanceId: context?.pageInstanceId,              // 原样转发，不要自己生成
      route: context?.route,
      origin: context?.origin,
    }),
  })
  if (!response.ok) throw Object.assign(new Error('获取对话令牌失败'), { status: response.status })
  const payload = await response.json()
  const data = payload.data ?? payload                      // 业务系统有统一包装时在这里解包
  return { token: data.token, expiresIn: data.expiresIn }
}
```

3. 如果业务系统用 HttpClient 拦截器加认证头，换票请求也要带上同样的头。
4. 仅在另行委托业务资源接入时，跨页面导航的页面动作用 bridge 的 `onNavigate` 调 `router.navigateByUrl`，目标页注册完动作后再 `chat.rebindPage(...)`。

## 自检

- [ ] 登录后每个页面只出现一个对话按钮；登录页、退出页、OAuth 回调页不出现。
- [ ] 打开对话能收到回复；浏览器 Network 里换票接口返回 200，没有 401 / 403。
- [ ] 退出登录后对话被销毁，再用另一个账号登录，看不到上一个人的对话。
- [ ] 来源不在白名单的页面打开时被拒绝（403）。
- [ ] 让 AI 调用 `reachai_doctor`（projectCode="{{projectCode}}"），「嵌入对话接入策略」一项为 PASS。

## 常见问题

- **403**：来源不在该项目凭据允许的来源里，或这个账号没有该智能体 / 页面的权限。
- **401**：换票接口没带上业务登录态（检查 `credentials: 'include'`、Cookie 域、CSRF 头）。
- **没有样式或布局错乱**：没有引入同一版本的 `style.css`，或打包时丢了它引用的图片资源。
- **pageInstanceId 不一致**：不要自己生成，SDK、换票接口、会话和 Page Bridge 必须用同一个。
