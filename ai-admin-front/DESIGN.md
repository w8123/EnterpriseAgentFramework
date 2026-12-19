# 管理端设计与组件

工作台首先要让人看清自己正在操作哪个系统、哪个对象、操作会产生什么结果。先核对路由、`MainLayout.vue`、项目作用域和共享状态，再决定页面结构。

## 按任务选择布局

| 使用场景 | 默认结构 | 应保留的行为 |
| --- | --- | --- |
| 浏览、检索与批量处理 | `PageHeader` 放标题和主操作，筛选、表格和分页连续排列 | 刷新保留用户输入，批量操作显示作用范围，宽表在局部滚动 |
| 查看或编辑对象 | 概要与当前操作靠近，复杂参数按需展开 | 区分已保存、未保存、存在冲突和已失去权限，离开时保护输入 |
| Studio、画布及全屏编辑器 | 由路由布局和编辑器共同分配可用空间，工具围绕选中对象组织 | 保持选择、缩放、焦点和可用编辑区域，避免重复页头和嵌套滚动 |
| 嵌入业务页面的对话 | 复用对话组件和宿主适配层 | 隔离宿主样式和会话，复用流式输出、审批与身份链路 |

页面的具体列数、卡片数量与按钮文案由页面任务决定。新增布局先核对现有组件和布局检查器，确需独立布局时补充相应行为测试。

## 状态与操作

- 切换项目、账号、标签或路由时，丢弃旧请求结果并撤销过期确认。提交前核对目标对象，权限、版本和执行结果以服务端为准。
- 区分加载中、空数据、局部缺失、无权限和请求失败。可以恢复的错误在操作附近给出下一步，短暂通知不能成为找回错误的唯一途径。
- 操作中防止重复提交。审批通过、请求送达和业务完成分别显示。推荐操作可以填入草稿，执行仍遵循相应的确认和授权。
- 键盘能到达全部操作，图标有可访问名称，焦点清晰可见。输入法组词时回车不提交。窄屏允许主操作换行，状态不能只靠颜色区分。

## 主题的唯一维护位置

| 层 | 位置 |
| --- | --- |
| 品牌 | `src/styles/tokens/_brand.scss` |
| 语义颜色、表面、边框和状态 | `src/styles/tokens/_semantic.scss` |
| 控件密度 | `src/styles/tokens/_density.scss` |
| 页面间距与布局节奏 | `src/styles/tokens/_layout.scss` |
| 材质与回退 | `src/styles/_glass.scss` |
| Element Plus 映射与组件配方 | `src/styles/` 下的 `_element-plus.scss`、`_components.scss`、`_overlays.scss` |
| 折射层 | `src/components/common/LiquidGlassLayer.vue` |
| 用户偏好 | `src/composables/useTheme.ts` |

业务页面使用现有 token，不散落硬编码颜色，不单独判断减少透明度，也不复制模糊、高光、厚边、阴影或实色回退。新材质先扩展公共语义与组件。减少透明度、暗色、强制颜色和不支持滤镜的回退由公共层处理。

## 公共组件与宿主

从 [liquid-glass 公共入口](src/components/common/liquid-glass/index.ts) 选取页面、筛选、表格、输入、操作和提示组件。属性、事件、插槽和原生引用查对应实现。业务页面负责数据、校验、权限和操作结果。

普通弹窗和抽屉使用 `AppDialog` / `AppDrawer`。保留挂载范围、焦点循环、Escape、取消和关闭回焦。非模态面板应允许继续操作画布。画布表达的节点能力受 [Workflow 执行与发布契约](../docs/workflow.md#graphspec-与发布)约束。

管理端与 SDK 的对话样式共用 `src/conversation/styles/conversation-tokens.css`。SDK 从自身根节点读取主题，避免宿主 `html.dark` 和同名变量干扰。

## 如何验证

在 `ai-admin-front` 运行受影响的行为测试和 `npm run build`。下表中的脚本通过 `npm run <名称>` 执行。

| 改动 | 对应检查 |
| --- | --- |
| 主题与组件 | `check:glass-theme`、`check:dark-theme-compatibility`、`check:glass-components` |
| 弹层、布局和页头 | `check:overlay-migration`、`check:page-rhythm`、`check:page-header-family` |
| 工作流编辑器 | `check:workflow-layout`、`check:studio-canvas` |

浏览器检查桌面和窄屏、亮暗主题、减少透明度、键盘、失败恢复和上下文切换。涉及 SDK 时用实际宿主验证隔离。新增第三方算法或素材同步 [THIRD_PARTY_NOTICES](THIRD_PARTY_NOTICES.md)。
