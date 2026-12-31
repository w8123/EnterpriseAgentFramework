# 在业务页面嵌入助手

> 适合：开发者。读完你会把一个已发布的 Agent 放进业务系统页面右下角，员工用业务系统的登录身份直接和它对话。

## 做完你会得到什么

业务系统每个页面右下角出现 ReachAI 助手（就像一键体验里的芋道）。员工不用另外登录，AI 以员工本人身份查数据、办业务。

## 开始前你需要

- 一个已发布的 Agent，见 [配置和调试 Agent](agent.md)。
- 业务系统已经接入 SDK，并实现了 [身份解析](business-identity.md#第-1-段身份解析嵌入助手时需要)。Starter 会提供 `POST /reachai/embed/token` 这个换令牌接口。
- 业务页面的访问地址（协议、域名、端口），比如 `https://erp.example.com`。

## 向业务系统开放独立的只读助手

已有项目助手按下方步骤配置。已在独立智能体中挂载并发布只读业务来源时，可按以下方式选择允许查询的系统。

1. 应用管理员在 **Agent → 嵌入** 填宿主系统编码，选 **业务系统嵌入** 或 **员工门户**，输入该入口的完整来源域（协议、主机和非默认端口，不带路径），选择平台人员和本次可查询的系统。核对线上版本 ID，点 **提交给宿主确认**。两种入口或不同域名需分别申请。
2. 另一位有该项目写权限的管理员在宿主系统的 **业务能力 → 更多 → 独立助手授权** 核对应用 ID、版本、来源域、受众和系统范围，点 **批准使用**。任一方均可撤销，重新发布后需要重新申请。员工还需拥有独立应用的使用权。
3. 业务系统嵌入时，按下方代码传独立应用的精确 Agent ID。宿主凭据仍须允许此 ID 和来源域。员工门户入口从本系统原有对话打开，在 **我的助手** 中切换。提交门户申请时填平台公开来源域。
4. 宿主后端用已验证登录签发 **businessSessionId** 和 **businessSessionExpiresAt**（秒级时间戳），登出时调用 SDK 的 **revokeBusinessSession**。会话标识需每次登录独立，使用 32 至 128 个字母、数字、下划线或连字符组成的高熵值。平台依据宿主账号唯一关联到人员，再按每个目标系统的绑定和权限执行。绑定缺失、歧义和失效会阻止对应访问。
5. 只读助手只接受文本，每次提问独立处理，不恢复历史，不开放页面动作、附件、个人记忆、托管执行或业务写入。切换登录人员或宿主时销毁旧 SDK 实例再挂载。

### 在嵌入对话中办理业务

新版嵌入 SDK 在初始化选项中显式设置 `businessWrites: true` 才显示办理表单。开启表单不会产生授权。文本查询、页面动作和办理单分别核验。

- 项目 Agent 要求有效业务登录、所属项目会话和目标项目对该候选版本的“所属项目助手”写授权。
- 独立 Agent 还需在申请 **业务系统嵌入** 时勾选 **允许办理的项目**，由另一位宿主管理员确认。原只读申请继续只读，员工门户不支持办理。仅授权办理、不授权查询的宿主只开放表单，不调用文本助手。目标项目还需单独核准“已获写授权的宿主”入口。
- 建立对话会话后，有权办理的员工可选择 **办理业务**，填写操作与参数，点 **预检**。按提示确认或提交审批。获批后按策略执行或由本人继续。点击 **刷新进度** 核对回执。保留申请编号，可在原会话中点 **按申请编号续办**。派发中断或结果未知时不要新建相同操作。切换人员时销毁原 SDK 实例。

项目助手要使用个人记忆，请先[设置个人记忆](agent.md#设置个人记忆)。用两个不同的业务账号登录，分别从 **我的记忆** 核对所属系统、个人设置和待确认项。若要让员工选择[查询默认值](capabilities.md#允许员工设置查询默认值)，还需发布对应的只读来源声明。宿主页面不要把偏好拼进提示词或代替本人确认。

## 第 1 步：在 Agent 里配置嵌入

打开 Agent，点页面右上方的 **嵌入**。

![Agent 的嵌入设置](../images/manual/dev-agent-embed.webp)

1. **可以嵌入的业务系统**：列出这个 Agent 能嵌进哪些业务系统。项目已配置 **业务系统页面地址** 时，平台会自动将其域名（协议、域名、端口）加入默认 **来源白名单**；有内外网双域名或子域名时，点「设置」即可直接在此补充来源白名单、切换当前 Agent 授权（或勾选「允许该业务系统嵌入全部已启用 Agent」），并在高级选项按需调整 **令牌有效期**（默认 10 分钟，到期前助手自动续签）。新项目首次接入时也可由 SDK 初始化策略，后续注册保留管理员设置。
2. **检查能否打开**：选业务系统，填业务页面地址，点 **检查**，逐项检查凭据、来源白名单、Agent 授权和浏览器跨域。若仅因域名未放行或当前 Agent 未授权而受阻，有管理权限的用户可直接点 **一键放行此域名并授权当前 Agent** 当场完成放行并重新校验。
3. **接入代码**：选好业务系统并检查通过后，点「复制」。保留代码中两处相同的 `agentId`。如果允许列表只写了 Agent ID 或唯一标识（`keySlug`）中的一个，换令牌时必须使用列表里的那个值。切换业务系统后请重新检查并复制。

## 第 2 步：在业务前端挂载助手

先引入平台提供的嵌入 SDK（接入代码里有加载方式，样式文件 `style.css` 也要一起引入）。请使用同一次生成的代码，保持脚本和样式指向同一个版本目录；升级时从 Agent 的「嵌入」页重新复制两者，不要只替换其中一个。然后：

```javascript
const chat = await ReachAI.createEafChat({
  mount: '#reachai-chat',                 // 页面里放助手的容器
  agentId: 'erp-assistant',               // Agent 编码
  apiBase: 'https://reachai.example.com', // ReachAI 地址
  position: 'bottom-right',
  pageAwareness: true,                  // 全局启用页面概况和近期操作
  tokenProvider: async (context) => {
    // 向业务系统自己的后端换令牌，带上业务系统的登录凭证
    const response = await fetch('/reachai/embed/token', {
      method: 'POST',
      credentials: 'include',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        agentId: 'erp-assistant',
        pageKey: context?.pageKey,
        pageInstanceId: context?.pageInstanceId,
        route: context?.route,
        origin: context?.origin,
      }),
    })
    if (!response.ok) throw Object.assign(new Error('获取对话令牌失败'), { status: response.status })
    return response.json()   // { token, expiresIn, sessionHint }，有业务包装时要解包
  },
})
```

要点：

- 令牌**只能**由业务后端换取。浏览器不持有项目密钥，也不能自己指定用户。
- 业务系统用 Token 头认证（而不是 Cookie）时，在 `fetch` 里带上同样的认证头。
- 保留换令牌接口的 HTTP 状态码。401 表示没登录，403 表示没权限或来源不在白名单，助手会给员工不同的提示。

已为 Agent [配置托管执行器](agent.md#选择托管执行器)时，可在 `createEafChat` 的参数中加入 `showDelegationRequest: true`。这会显示 **请求委派（仅本轮）** 复选框，默认隐藏。勾选后发送一次即清除。该选项只控制入口，实际执行受已发布版本和平台策略约束。

一键体验里芋道的前端接法见 [芋道 ERP 接入实战](yudao-example.md)。

### 让员工选择模型

在[智能体编辑页](agent.md#员工选模范围)配置并发布，宿主无需传入模型清单。若使用同源代理，请允许携带 Embed 身份的 `GET /api/embed/chat/options`，保持原响应状态并禁止缓存。SDK 在首问前读取选项。账号、项目或智能体变化时销毁旧实例，避免沿用前一位用户的会话和模型。

`memories: false` 隐藏「我的记忆」管理入口，`aiTools: false` 隐藏「在我的 AI 工具中使用」。是否可以跳过本轮个人记忆由服务端返回。核对 [员工端操作](../business/use-assistant.md#第-1-步找到助手)时，还要测试没有会话和已经发过消息两种状态。

### 定制主题与重写样式

通过 `theme` 参数或挂载容器上的 CSS 变量定制助手外观，无需修改 SDK 样式文件，也无需使用 `!important` 覆盖内部实现类名：

```ts
const chat = await ReachAI.createEafChat({
  mount: '#reachai-chat',
  agentId: 'erp-assistant',
  apiBase: 'https://reachai.example.com',
  tokenProvider,
  theme: {
    preset: 'metro-green',              // 官方 7 色预设：tech-purple / metro-green / deep-ocean / aurora-cyan / coral-rose / solar-gold / nebula-violet
    brandName: '青铁智慧运营助手',
    brandSubtitle: '本人身份执行 · 实时数据直连', // 可选副标题，省略时标题单行居中
    brandLogoUrl: '/logo-assistant.svg', // 可选品牌图标（仅接受同源相对路径或 http/https 地址）
    launcherVariant: 'badge',           // 收起态入口：'badge'（默认品牌色圆形徽章）| 'pill'（胶囊带名称）| 'prism' | 'none'
    launcherOffsetY: 72,                // 收起时让开业务页面的悬浮按钮
    panelOffsetY: 20,                   // 展开时靠近页面底部
    panelRadius: 12,                    // 可选：面板外圆角
    cardRadius: 10,                     // 可选：消息卡与输入框圆角
  },
})
```

桌面端省略偏移时，面板距底部 20px，入口距底部 24px。分别用 `panelOffsetY` 和 `launcherOffsetY` 覆盖，也支持对应的 `--reachai-chat-panel-offset-y` 和 `--reachai-chat-launcher-offset-y`。小窗口会限制可用高度和偏移。

如果业务系统页面自带悬浮入口（例如品牌 3D 形象头像球），可传入 `launcher: false`（或 `theme.launcherVariant: 'none'`）关闭 SDK 内置入口，并通过 `onOpenChange` 联动隐藏/恢复宿主头像，避免展开面板时重叠：

```ts
const hostTrigger = document.querySelector<HTMLElement>('#host-ai-avatar')!
const chat = await ReachAI.createEafChat({
  mount: '#reachai-chat',
  agentId: 'erp-assistant',
  apiBase: 'https://reachai.example.com',
  tokenProvider,
  position: 'bottom-right',
  initialOpen: false,
  launcher: false,
  onOpenChange: (open) => {
    hostTrigger.hidden = open
  },
})
hostTrigger.addEventListener('click', () => chat.open())
```

也可以直接在业务系统的样式表中对挂载容器声明公开 CSS 变量，或使用稳定的 `[data-reachai-part]` 语义钩子微调局部外观：

```css
#reachai-chat {
  --reachai-chat-width: 400px;
  --reachai-chat-height: 580px;
  --reachai-chat-offset-x: 20px;
  --reachai-chat-panel-offset-y: 72px;
  --reachai-chat-launcher-offset-y: 72px;
  --reachai-chat-panel-radius: 12px;
  --reachai-chat-card-radius: 10px;
  --reachai-chat-header-bg: #0f172a;
  --reachai-chat-header-text: #ffffff;
}

/* 稳定部件钩子：panel / header / more-button / more-menu / menu-skip-memory / model-selector / status-bar / message-list / message-user / message-assistant / a2ui-card / confirm-card / result-table / composer / office-files / launcher */
#reachai-chat [data-reachai-part='header'] {
  border-bottom: 1px solid rgba(255, 255, 255, 0.14);
}
```

> 注意：不要用 CSS 隐藏或遮挡写操作确认卡（`[data-reachai-part="confirm-card"]`）、受阻提示与页面共享隐私提示，保留用户核对与取消的可见操作区。

### 注册只读业务组件

在 `createEafChat` 的初始化参数里加入 `resultComponents`。只登记宿主自己信任的同步渲染函数，每个聊天实例独立。以下示例显示各组容量。

```ts
resultComponents: {
  'team.capacity'(target, data) {
    const list = document.createElement('ul')
    for (const [team, capacity] of data.rows) {
      const item = document.createElement('li')
      item.textContent = `${team} · ${capacity} 人`
      list.append(item)
    }
    target.append(list)
    return () => list.remove()
  },
},
```

将 [Workflow 列表节点](../workflow.md#等待用户与恢复)的组件键设为 `team.capacity`，依次展示组名、容量两列。键名最多 80 个字符，用点分隔至少两段，每段以英文字母开头，后续可用英文字母、数字、下划线和短横线。

普通 Agent 与 Workflow 可复用这组只读视图。SDK 随新消息声明最多 32 个本地组件键，普通 Agent 只可建议已协商的键。自定义业务组件不依赖特定模型或推理引擎。

组件只接收挂载点和只读的 `title`、`headers`、`rows`，单元格均为展示字符串。用 `textContent` 写入数据，按需返回清理函数。SDK 不向函数传递凭据、未展示列或提交动作。组件在宿主页内执行，请随应用发布，勿由模型或流程加载代码。未注册、渲染报错或未生成内容时显示表格，员工也可以切回表格。

### 在全局布局启用页面感知

将上面的初始化代码放在业务应用的公共布局。单页应用切换路由时保持同一个助手，多页应用在共用模板中引入。升级旧版时同步替换 SDK 和样式，并显式设置 `pageAwareness: true`。省略该选项或设为 `false` 时不采集。

助手会在用户发消息时读取当前页面的标题、导航、弹窗、按钮、表单标签、列名、选中数量、提示和近期操作。使用原生 HTML 或常见组件的页面通常无需逐页注册。给控件提供清晰的标题、`label` 或 `aria-label` 可以改善识别。把敏感区域或整个页面标为 `data-reachai-private`，例如 `<section data-reachai-private>…</section>`。上传前在代表性业务页面核对 **共享页面概况 → 预览** 和 **预览表格和表单**。若提示或字段中仍会出现敏感数据，先排除相应区域。

感知范围为当前文档。iframe 内部、画布、未渲染的分页数据和仅存在于前端状态中的业务信息可能不可见。需要可靠查询完整数据时使用授权业务能力。需要助手执行具体页面动作时再按第 4 步注册。系统介绍在 [项目背景](connect-project.md#填写项目背景) 中统一维护。

页面标识由服务端依据当前嵌入会话和启用中的页面登记核对。浏览器提交的标题、选中项和经同意共享的表单值只提供当轮线索，不能证明业务值、身份或授权。提问中的明确月份、对象和范围优先。页面切换后要重新核对，无法唯一确定范围时由助手澄清。退出登录时销毁挂件并清理会话，防止下一位员工沿用上一位的页面信息。关闭页面感知后仍可直接按指标和条件提问。

### 验证项目助手的交互卡片

新版嵌入 SDK 自动协商 [A2UI 交互式回复](../agent.md#对话中的-a2ui)。使用平台提供的脚本和样式即可，无需宿主解析卡片、开启页面感知或为每个接口注册控件。服务端根据本轮已授权的查询、参数契约和实际候选决定能提供哪些控件。旧客户端或不支持的场景仍可使用文字回复或基础表单。

在业务页用实际员工账号核对以下行为。

- 给只读查询留空一个必要的月份。年月选择器应能切换年份、点选月份，时间范围应阻止结束时间早于开始时间。核对运行记录中的实际入参。**本月**、**上月** 按浏览器的日历计算，最新有数据的期间需从业务系统获得。
- 选择有分组的候选，核对搜索、同名项的所属分支和多选上限。搜索只筛选本次卡片的候选。改变前置选项后，隐藏的条件应清空。提交时 SDK 传回候选引用，具体业务值由服务端按原绑定解析。
- 若出现 **选择或上传办公文件**，点开后应进入当前会话的办公文件面板。仅支持附件分析的会话可提供此入口，文件选择随下一条消息发送。宿主反向代理还需允许已授权的文件接口。不要用表单传路径、链接或文件标识。
- 只读补参不会授予写权限。验证写操作时，核对本人确认、指定审批人处理及执行回执。确认卡中的变更对照只显示申请中可核实的修改前后值。请保留受阻提示，不要把普通选择按钮当作审批入口。

恢复同一会话时，只有最近一轮经服务端确认仍在等待的补参卡可以继续提交。自行实现聊天客户端时请遵循[提交与历史接口](../contracts/public-routes.md)，保留文本回答和同一次提交的幂等键。

## 第 3 步：退出登录时

员工退出业务系统时，调用 `chat.destroy()` 销毁助手，停止续签。

想让已经签发的令牌也立刻失效，在身份解析里多返回业务登录会话的标识，并在退出时由业务后端调用 `ReachAiEmbedTokenClient.revokeBusinessSession(sessionId)`。这个通知要可靠重试，网络失败不能当作已撤销。

## 第 4 步（可选）：让 AI 操作页面

除了调用后端业务方法，AI 还可以直接操作当前页面：筛选列表、跳转、填表单。比如员工说「只看罗技的产品」，AI 直接在产品列表页上筛选。

在页面里用 `createEafPageBridge()` 显式注册这个页面允许的动作，再把 bridge 交给助手。进入「项目详情 → 业务资源管理 → 页面管理」，按当前任务选择视图。

- **按页面** 可点 **筛选 → 页面状态**，查看每个页面的动作数量和审核汇总。点页面名进入 **概览与动作**。已关联页面数据项时，可点 **查看关系图** 核对[数据来源](capabilities.md#页面数据项与数据来源)。点 **批量选择** 后可勾选页面并[调整资源归属](capabilities.md#调整资源归属)。动作跟随所属页面。
- **按动作** 可按动作名称或标识搜索，点 **筛选 → 效果审核** 缩小范围。此时暂停页面状态筛选，切回 **按页面** 后恢复。点所属页面名称可查看页面详情，点动作或 **核对效果** 可在 **概览与动作** 中定位相应操作。首次登记或已撤销的动作显示「待审核」。原审核因契约变更失效时显示「契约变化待重审」。审核或撤销成功后列表自动更新。

「已审核」表示当前动作的效果声明有效。员工权限、宿主连接和实际执行结果仍需分别核对。在 **接入诊断** 检查当前版本的真实记录。页面登记、模块开放和效果审核都不会产生浏览器回执。动作的验证结果取自同一项目、页面和动作的最近一次成功或失败回执。契约或所依赖的审核版本变化后显示「验证已过期」。页面汇总只统计启用的动作，全部成功才显示「验证成功」。

点 **添加页面** 可直接选择主归属，默认选中当前业务模块。已有 SDK 或接入页面可补充不同标识的手动动作，修改页面路径或原有动作请回来源项目。已有页面的手动维护、宿主上报、删除确认及接入入口在页面详情的 **页面维护** 中。嵌入式对话记录统一在 **运行中心 → 对话** 按业务系统筛选查看。允许嵌入的域名与 Agent 范围统一在 **Agent → 嵌入** 面板维护。也可以从 **交给我的 AI** 复制说明给本地编码工具分析改造，并在 **AI 改造记录** 中统一对账，详见[交给我的 AI](ai-tool-handoff.md)与[AI 改造记录](retrofit.md)。

在页面详情的 **可调用操作** 中选择操作，点 **审核操作效果**。由拥有该项目工作流发布和嵌入管理权限的管理员核对动作、目标路由和输入契约，填写已核对的实施版本，为每个输入字段填写唯一且互不包含的业务名称，再填写业务目标，选择“仅查询页面”“仅填写页面草稿”或“可能持久化业务数据”，确认责任后提交审核。目录未提供版本时，仍由管理员在核对实际实现后填写版本声明。当前审核仅支持顶层文本、数字和布尔字段；页面草稿至少需要一个字段。若填写会自动保存、提交或引发其他持久化效果，应选择“可能持久化业务数据”；拿不准时不要审核。未审核或审核已失效的操作效果为未知，版本或作用范围变化后须重新审核。需要撤销时，在同一处勾选确认并点 **撤销审核**。

审核的实施版本与字段名称是受信业务方对行为的声明，平台不会因此证明浏览器实际代码的行为。审核前应检查实现，包括自动保存和间接写入；业务数据写入应使用受业务系统权限约束的后端方法。业务目标和字段名称应填写用户会直接说出的短语，例如“个人信息”“昵称”“地址”；当前匹配要求原话包含对应短语，不会自动识别同义词。

对已选模块，编程工具默认检查每个页面的实际控件，注册对应操作。筛选操作应复用页面查询函数，更新可见控件和列表，等待请求完成后再返回结果。用 `metadata.implementationRef` 标明实现版本，用 `metadata.permissionKey` 关联业务权限。查询字段用 `title` 提供业务名称，枚举可成对声明 `enum` 与 `x-enumLabels`，例如 `{"type":"integer","title":"订单状态","enum":[0,1],"x-enumLabels":["待支付","已支付"]}`。仅查询页面时，助手可用原话中唯一明确的已审核选项匹配枚举值。草稿和写入不适用该规则。

默认确认框优先显示宿主注册的动作标题，并把简短的文本字段名称和值一起展示。完整动作标识和参数始终保留，便于逐项核对。单页应用在创建页面桥时可传入 `navigationTargets: { orders: { name: '销售订单', route: '/orders' } }`。只有页面标识和路径都匹配，确认框才显示该名称。宿主仍需在 `onNavigate` 中校验路由与员工权限。跳转回执送达且目标页就绪后，调用 `chat.rebindPage({ bridge, page })` 绑定新页面。

只读查询和草稿填写可在 [Agent 配置](agent.md)的 **能力管理** 中开启 **页面操作**。仅查询页面要求目录风险为 READ 或 READ_ONLY。确认页面使用静态路由并已连接页面桥，按员工角色配置动作权限。需要跨文档续办时，请使用 Workflow。

如需把草稿操作绑定为固定流程，审核后在 Workflow Studio 完成接入。

1. 新建或打开属于该项目、类型为“页面副驾驶”的 Workflow。添加页面动作节点，选择本项目已登记的页面与动作，并选中这个节点。
2. 在右上角 **更多操作** 中点 **从已审核页面动作构建草稿**。检查弹窗中的动作和替换提示，确认后才会替换当前画布；这一步不会保存、发布或绑定 Agent。
3. 保存、校验并发布 Workflow，再将已发布版本绑定到目标 Agent。保存时会自动绑定所选目标页面并保留已有绑定；如果已绑定其他目标页面，会提示冲突，需要先核对现有绑定。Agent 绑定时填写非空且稳定的权限标识，并按实际动作配置权限。受限草稿中的节点和字段只读；需要改用其他动作时，先在更多操作中选择 **退出受限页面草稿**，再重新构建并审核。
4. 以实际业务用户身份回到业务系统，从其他页面发起请求并核对确认框、跳转和字段值。如果动作只填写表单，还需由用户检查并点击业务页面的确认按钮；只有业务系统返回成功并重新读取后才能确认已保存。未配置的字段不会被修改。

构建只增加受限校验，不能代替管理员审核；审核失效、路由或输入契约变化时需重新审核。旧 Workflow 不会自动获得受限草稿能力，需按上述步骤重新构建并发布。

业务系统使用整页跳转时，可配置多文档导航，在目标页重新验证业务登录后继续原操作；普通同标签跳转也可通过短期迁移票据保留对话。请按[嵌入接入协议](../integration.md#嵌入业务页面)处理确认、票据失效和失败恢复，并逐页验证已登录用户与目录路由。

## 第 5 步：验证

逐项测：

1. 员工登录后右下角出现助手，问一句能查到自己的数据。
2. 换一个权限不同的员工，结果不同。
3. 退出登录后助手消失或提示重新登录。
4. 用白名单外的地址打开页面，助手加载失败。
5. 在隔离环境验证写操作。按项目配置核对每一步是否直接办理、要求确认或需要审批，并核对实际回执。

## 遇到问题

**对话正常，员工从助手复制的 Codex 配置却连不上。** 如果用业务站点同源代理，并开启了员工 AI 工具接入，检查生成配置的服务地址。在业务站点只将准确路径 `/mcp/employee` 转发到 ReachAI 员工 MCP 入口，保留授权头、请求方法和流式响应。避免转发整个 `/mcp` 或管理 API。用员工连接执行工具发现，并核对可见范围。平台开发连接与员工连接的凭据不能混用。

**助手不出现。** 打开浏览器控制台看报错。常见原因：SDK 脚本或样式没加载、`apiBase` 写错、容器元素不存在。

**Vite 2 开发预览正常，生产构建报 `Transforming async generator functions` 或 `Transforming for-await loops`。** 嵌入 SDK 的流式响应使用异步迭代。若宿主支持的浏览器都兼容 ES2020，可在 `vite.config.js` 设置 `build: { target: 'es2020' }`，再执行生产构建。需要兼容旧浏览器时，先核对宿主的转译工具链和运行环境。验收时使用真实 Agent 配置打开页面，确认能收到流式回复。

**换令牌返回 403。** 核对来源白名单、Agent 使用范围和[身份解析中的平台租户](business-identity.md#第-1-段身份解析嵌入助手时需要)。嵌入预检不会验证真实登录用户的属性。

**换令牌返回 401。** 业务后端没拿到登录态。检查 `fetch` 有没有带 Cookie 或认证头，`/reachai/**` 有没有被登录拦截挡住。

**升级 ReachAI 后助手 403。** 新版换令牌接口要求请求正文签名，业务系统里的 Starter 也要升级到同版本。

更多参数和细节见 [eafChat.ts](../../ai-admin-front/src/sdk/eafChat.ts)、[eafPageBridge.ts](../../ai-admin-front/src/sdk/eafPageBridge.ts)。

## 下一步

- [发布 MCP 服务给员工](publish-mcp.md)
- [在业务系统里用 AI 助手（业务人员视角）](../business/use-assistant.md)
