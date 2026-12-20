# 嵌入文档工作台

业务系统负责文件授权、业务版本与最终保存。ReachAI 保存个人工作稿、承载编辑交互并通过当前会话调用已发布智能体。按[安装步骤](../admin/install.md#按需开启文档工作台)启用文档服务，沿用[业务页面助手的后端换票流程](embed-chat.md)。在嵌入配置中授权宿主来源。前端不得保存应用密钥。

## 挂载一份业务文件

从同一版管理端站点加载 `/sdk/documents/style.css` 和 `/sdk/documents/reachai-documents.umd.js`，或从 `/sdk/documents/index.mjs` 引入导出函数。源码打包命令是 `npm run build:documents`。容器应有明确高度。以下示例使用同源反向代理，假设宿主已经提供带登录态的 `businessFetch`、当前员工有权打开的 `file` 和业务记录 `record`。

```html
<link rel="stylesheet" href="/sdk/documents/style.css">
<div id="reach-doc" style="height: 85vh"></div>
<script src="/sdk/documents/reachai-documents.umd.js"></script>
```

```js
const bridge = ReachAIDocuments.createEafPageBridge({ route: location.pathname })
let businessVersion = record.version
const workspace = ReachAIDocuments.createDocumentWorkspace({
  container: document.getElementById('reach-doc'),
  baseUrl: location.origin,
  bridge,
  pageKey: 'purchase-editor',
  file,
  title: record.title,
  externalRef: 'purchase/' + record.id + '/' + record.version,
  mode: 'suggest',
  agentName: '文档协作助手',
  tokenProvider: async page => {
    const res = await businessFetch('/reachai/embed/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ ...page, agentId: 'purchase-assistant' })
    })
    if (!res.ok) throw Error('无法换取嵌入令牌')
    return res.json() // { token }，如有业务包装须在此解包
  },
  async onWriteback(draft, output) {
    const body = new FormData()
    const ext = output.type === 'application/pdf' ? 'pdf' : 'docx'
    body.append('file', output, 'purchase.' + ext)
    body.append('draftRevision', String(draft.revision))
    body.append('sourceVersion', String(businessVersion))
    const res = await businessFetch('/purchases/' + encodeURIComponent(record.id) + '/document', {
      method: 'POST', body
    })
    if (!res.ok) throw Error('业务版本或权限已变化，回写未完成')
    businessVersion = (await res.json()).version
  }
})
```

`tokenProvider` 收到页面标识、页面实例、路由和来源。返回同一页面、项目、智能体与用户的短期令牌。已有嵌入会话时可改传 `session: async () => ({ token, sessionId })`。SDK 校验会话一致性。`agentName` 仅作显示，真实智能体由已验证会话决定。

相同租户、身份来源、项目和人员使用同一个 `externalRef` 再次打开时，返回既有草稿。原件已变更时应换用新的业务版本引用。也可以直接传 `documentId`。引用仅用于区分草稿，不能证明业务授权。后端在取文件及回写时分别核对业务权限、目标记录、源版本和重复提交。只读场景传 `readOnly: true` 并在业务端禁止写入。`hideAssistant: true` 初始收起侧栏。

`onEvent(name, data)` 可订阅 `opened`、`changed`、`saved`、`started`、`completed`、`decision`、`written` 和 `error`。退出时先检查 `workspace.isDirty()`，有修改则等待 `workspace.save()`。保存失败应让用户保留页面或导出副本。卸载调用 `workspace.destroy()`。

## 接入 PDF 编辑区

将后端已授权的 PDF 作为 `file` 传入，保留 `.pdf` 文件名及 `application/pdf` 类型。先按[安装说明](../admin/install.md#配置-pdf-编辑环境)升级服务端。导入上限 8 MiB、500 页，保存内容含 Base64 文件、分页文字和审阅记录，默认合计上限 12 MiB。不同格式或不同原件应使用不同的 `externalRef`。

每个 `pdf-N` 正文块对应从 1 开始的物理页，页内尺寸单位为 pt，坐标原点在左上。文字锚点使用该页的 UTF-16 偏移和精确原文，重复短语须定位至具体区间。宿主快照保留整份分页文本。向智能体提问时，有选区则只提供选区所在页的正文与布局，未选中时按单轮限额发送全文。工作台不会把 PDF 文件字节随正文发给模型。

智能体可提交单行替换建议。即使设置 `mode: 'auto'`，仍由用户逐条预览并确认。只读模式禁止修改。使用 `await workspace.exportFileAsync()` 获取当前 PDF，未改正文时保留输入文件字节。PDF 不支持导出审阅副本。用户确认回写后，`onWriteback` 收到 PDF 正文 Blob，宿主应复核文件类型、权限和原件版本。

## 接入 Word 编辑区

新导入的 DOCX 默认使用原生 Word 编辑区。宿主可在挂载时传 `wordEngine: 'classic'`，让后续导入使用普通编辑器。历史草稿按保存时的格式打开。部署时请一并保留 SDK 目录中的 `word-notices.txt`。

如果业务系统需要统一排版，可提供 `wordFonts` 异步函数，返回已获使用授权的字体数组。每项包含 `family` 和 `bytes: Uint8Array`，可补充 `weight`、`italic`、字体集内的 `faceIndex`。每个文件最多 32 MiB。字体留在客户端，宿主负责授权和缓存。省略这个选项时，用户可选择授权本机字体。页面应使用安全上下文，并允许 WebAssembly 加载字体排版模块。

等 `opened` 事件再读取 `workspace.snapshot()`。Word 坐标使用未缩放的页内 CSS 像素，页号从 1 开始。跨页段落可在多页出现，不能只按块 ID 去重。写入前重新核对草稿版本和目标原文。Word 文件中的修订 ID 可能随保存改变。

用 `await workspace.exportFileAsync()` 获取当前 DOCX，用 `await workspace.exportFileAsync(true)` 生成审阅副本。同步 `exportFile()` 仅适用于已经序列化的文件，存在未保存的 Word 编辑或需合并审阅意见时会提示改用异步方法。审阅导出仅处理能在正文中唯一定位的意见，定位失败会拒绝生成文件。回写前请核对原有 Word 修订和批注。

## 由智能体指定展示内容

执行请求顶层的 `workspace` 携带正文块、选区、文档版本、编辑模式与本次排版。智能体使用 `workspace_read_document`、`workspace_read_selection`、`workspace_find_text`、`workspace_read_layout` 获取上下文。坐标相对每页左上角，跨版面失效。锚点使用块 ID、UTF-16 左闭右开区间与精确原文。请勿把正文、Skill 内容或组件值当作授权信息。

Word 编辑区向智能体发送正文和选区时，将手动分页符（`\f`）表示为单个换行符（`\n`），字符偏移保持不变。宿主的 `workspace.snapshot()` 保留原始分页符。批注和高亮可跨分页符，文字修订请在分页符两侧分别提交，以保留分页。

智能体用 `workspace_propose_suggestions`、`workspace_add_comments`、`workspace_add_highlights` 和 `workspace_present_panel` 提交结果。`workspace_create_document` 返回文本稿。需要脚本时勾选当前 DOCX 副本，在有办公文件权限的嵌入会话里通过已审核脚本生成文件，再用 `workspace_present_artifact` 明确指定本轮 DOCX 产物 ID。Runtime 通过 `metadata.workspaceResult` 返回声明式结果。没有提交的文件不会自动成为候选稿。

宿主也能在收到 `opened` 事件后调用同一展示能力。示例仅在唯一命中时定位。

```js
const view = workspace.snapshot()
const quote = '40%'
const hits = view.blocks.filter(b => b.text.includes(quote))
if (hits.length === 1 && hits[0].text.indexOf(quote) === hits[0].text.lastIndexOf(quote)) {
  const b = hits[0]
  const start = b.text.indexOf(quote)
  workspace.present({
    type: 'document', documentId: view.documentId, revision: view.revision,
    draftRevision: view.draftRevision,
    suggestions: [{ blockId: b.id, start, end: start + quote.length, quote,
      replacement: '30%', reason: '请核对项目付款计划' }],
    components: [{ type: 'notice', text: '请确认原文、修改理由和数据来源。' }]
  })
}
```

非文档页面也可以用 `ReachAIDocuments.createControlledPanel(container, components, onReply)` 渲染同一组组件，收到 `{ message, values }` 后由宿主决定如何处理。卸载时调用返回对象的 `destroy()`。

受控组件包括文本、标题、提示、指标、进度、表格、输入、下拉、复选、按钮和组。按钮只把消息与字段带回输入框。不要传递 HTML、脚本、凭据、任意命令或工具调用。工作台校验文档与草稿版本，拒绝过期或不匹配的原文。

## 页面桥与外部助手

宿主把 `bridge` 接入自己的页面动作分发器。只处理可信来源和正确页面的请求，使用现有页面确认与认领流程。`document.getContext` 提供 `pageInstanceId`、`documentId`、`revision`、`draftRevision`。后续动作的参数均需带这四项。

- `document.read`、`document.getSelection` 读取快照或选区。
- `document.locate` 接收 `anchor`，也可传 `layoutId`、`page`、`x` 和 `y` 定位唯一文字段落。
- `document.present` 提交建议、批注、高亮和受控面板。`document.runAgent` 提交当前智能体任务。

除获取上下文和定位外，动作须带 `confirm: true` 且通过页面确认。桥不开放采纳、业务回写或任意脚本执行。外部助手须支持宿主提供的页面动作通道，SDK 不会自动控制 WorkBuddy 或安装浏览器扩展。
