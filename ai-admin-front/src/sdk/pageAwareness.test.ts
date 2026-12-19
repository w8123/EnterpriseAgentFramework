import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPageAwareness, type PageAwareness, type PageObservation } from './pageAwareness'

async function flushMicrotasks(turns = 4): Promise<void> {
  for (let i = 0; i < turns; i += 1) {
    await Promise.resolve()
  }
}

describe('createPageAwareness', () => {
  let chatRoot: HTMLElement
  let awareness: PageAwareness | null = null

  const createSensor = (): PageAwareness => {
    awareness = createPageAwareness({
      exclude: (el) => chatRoot.contains(el) || el.classList.contains('reachai-chat-overlay'),
    })
    return awareness
  }

  beforeEach(() => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date('2026-12-15T10:00:00Z'))
    window.history.replaceState({}, '', '/erp/purchase/orders?tenant=101#list')
    document.title = ''
    document.body.innerHTML = ''
    chatRoot = document.createElement('div')
    chatRoot.id = 'reachai-chat-host'
    document.body.appendChild(chatRoot)
  })

  afterEach(() => {
    awareness?.destroy()
    awareness = null
    vi.unstubAllGlobals()
    vi.useRealTimers()
    document.body.innerHTML = ''
    document.title = ''
  })

  it('captures summary metadata by default without raw form values, cell contents, or route URLs', () => {
    document.title = '采购订单 - https://erp.internal.example.com/erp/purchase/orders'
    const page = document.createElement('div')
    page.innerHTML = `
      <aside class="el-aside">
        <ul class="el-menu">
          <li role="menuitem"><button type="button">系统设置菜单</button></li>
        </ul>
      </aside>
      <main class="el-main">
        <div class="el-breadcrumb" aria-label="面包屑">
          <span class="el-breadcrumb__item"><span class="el-breadcrumb__inner">采购管理</span><span class="el-breadcrumb__separator">/</span></span>
          <span class="el-breadcrumb__item"><span class="el-breadcrumb__inner">采购订单</span></span>
        </div>
        <div class="el-page-header__content">采购订单列表</div>
        <div class="el-tabs">
          <div class="el-tabs__header">
            <div class="el-tabs__item is-active" role="tab" aria-selected="true">待审核</div>
            <div class="el-tabs__item" role="tab">全部订单</div>
            <div class="el-tabs__item is-disabled" role="tab" aria-disabled="true">已归档</div>
          </div>
          <div class="el-tabs__content">
            <div class="el-tab-pane is-active">
              <form class="el-form">
                <div class="el-form-item">
                  <label class="el-form-item__label">* 供应商名称：</label>
                  <div class="el-form-item__content">
                    <input class="el-input__inner" value="深圳宏达电子有限公司" />
                  </div>
                </div>
                <div class="el-form-item">
                  <label class="el-form-item__label">单据编号：</label>
                  <div class="el-form-item__content">
                    <input class="el-input__inner" value="PO-20261215-008" disabled />
                  </div>
                </div>
                <div class="el-form-item">
                  <label class="el-form-item__label">制单人：</label>
                  <div class="el-form-item__content">
                    <input class="el-input__inner" value="王采购" readonly />
                  </div>
                </div>
                <button type="button" class="el-button el-button--primary">查询</button>
                <button type="button" class="el-button is-disabled" disabled>批量作废</button>
              </form>

              <div class="el-table">
                <div class="el-table__header-wrapper">
                  <table class="el-table__header">
                    <thead>
                      <tr>
                        <th class="el-table-column--selection"><label class="el-checkbox"><input type="checkbox" /></label></th>
                        <th><div class="cell">订单号</div></th>
                        <th><div class="cell">供应商</div></th>
                        <th><div class="cell">启用状态</div></th>
                        <th><div class="cell">操作</div></th>
                      </tr>
                    </thead>
                  </table>
                </div>
                <div class="el-table__body-wrapper">
                  <table class="el-table__body">
                    <tbody>
                      <tr class="el-table__row">
                        <td class="el-table-column--selection"><label class="el-checkbox is-checked"><input type="checkbox" class="el-checkbox__original" style="opacity: 0" checked /></label></td>
                        <td><button type="button" class="el-button el-button--link">PO-20261215-001</button></td>
                        <td>深圳宏达电子有限公司</td>
                        <td><div class="el-switch is-checked"><input type="checkbox" class="el-switch__input" style="opacity: 0" checked /></div></td>
                        <td><button type="button" class="el-button">审核</button></td>
                      </tr>
                      <tr class="el-table__row">
                        <td class="el-table-column--selection"><label class="el-checkbox"><input type="checkbox" class="el-checkbox__original" style="opacity: 0" /></label></td>
                        <td><button type="button" class="el-button el-button--link">PO-20261215-002</button></td>
                        <td>东莞精工五金厂</td>
                        <td><div class="el-switch is-checked"><input type="checkbox" class="el-switch__input" style="opacity: 0" checked /></div></td>
                        <td><button type="button" class="el-button">审核</button></td>
                      </tr>
                    </tbody>
                  </table>
                </div>
              </div>

              <div class="el-pagination">
                <span class="el-pagination__total">共 42 条</span>
                <span class="el-pagination__sizes"><span class="el-select__selected-item">20 条/页</span></span>
                <ul class="el-pager">
                  <li class="number">1</li>
                  <li class="number is-active">2</li>
                  <li class="number">3</li>
                </ul>
              </div>
            </div>

            <div class="el-tab-pane" aria-hidden="true">
              <button type="button" class="el-button">隐藏标签页按钮</button>
              <input aria-label="隐藏标签页字段" value="不应采集" />
            </div>
          </div>
        </div>
      </main>
    `
    document.body.appendChild(page)

    const sensor = createSensor()
    const summary = sensor.snapshot()
    const serializedSummary = JSON.stringify(summary)

    expect(summary).toEqual<PageObservation>({
      version: 1,
      title: '采购订单列表',
      breadcrumbs: ['采购管理', '采购订单'],
      tabs: ['待审核 (当前)', '全部订单', '已归档 (禁用)'],
      actions: ['查询', '批量作废 (禁用)', '审核'],
      fields: ['供应商名称', '单据编号 (禁用)', '制单人 (只读)'],
      columns: ['订单号', '供应商', '启用状态', '操作'],
      pagination: '第 2/3 页，共 42 条，20 条/页',
      selectedCount: 1,
    })

    // Strict summary-mode leakage checks
    expect(summary.selectedRows).toBeUndefined()
    expect(summary.visibleRows).toBeUndefined()
    expect(summary.formValues).toBeUndefined()
    expect(serializedSummary).not.toContain('深圳宏达电子有限公司')
    expect(serializedSummary).not.toContain('东莞精工五金厂')
    expect(serializedSummary).not.toContain('PO-20261215-001')
    expect(serializedSummary).not.toContain('PO-20261215-008')
    expect(serializedSummary).not.toContain('王采购')
    expect(serializedSummary).not.toContain('/erp/purchase/orders')
    expect(serializedSummary).not.toContain('tenant=101')
    expect(serializedSummary).not.toContain('系统设置菜单')
    expect(serializedSummary).not.toContain('隐藏标签页')

    // Details mode includes bounded column-labeled rows and editable non-sensitive form values
    const detailed = sensor.snapshot(true)
    expect(detailed.selectedRows).toEqual([
      '订单号: PO-20261215-001 | 供应商: 深圳宏达电子有限公司 | 启用状态: 开启',
    ])
    expect(detailed.visibleRows).toEqual([
      '订单号: PO-20261215-001 | 供应商: 深圳宏达电子有限公司 | 启用状态: 开启',
      '订单号: PO-20261215-002 | 供应商: 东莞精工五金厂 | 启用状态: 开启',
    ])
    // Only editable non-sensitive fields appear in formValues (disabled & readonly excluded)
    expect(detailed.formValues).toEqual(['供应商名称: 深圳宏达电子有限公司'])
  })

  it('supports Ant Design and Layui components, selects, switches, lists, and pagination', () => {
    const container = document.createElement('div')
    container.innerHTML = `
      <div class="ant-page-header-heading-title">库存调拨管理</div>
      <nav class="ant-breadcrumb">
        <span><span class="ant-breadcrumb-link">仓储中心</span><span class="ant-breadcrumb-separator">/</span></span>
        <span><span class="ant-breadcrumb-link">库存调拨</span></span>
      </nav>

      <div class="ant-tabs">
        <div class="ant-tabs-nav">
          <div class="ant-tabs-tab ant-tabs-tab-active"><div class="ant-tabs-tab-btn">调出单</div></div>
          <div class="ant-tabs-tab ant-tabs-tab-disabled"><div class="ant-tabs-tab-btn">调入单</div></div>
        </div>
        <div class="ant-tabs-content">
          <div class="ant-tabs-tabpane ant-tabs-tabpane-active">
            <div class="ant-form-item">
              <div class="ant-form-item-label"><label>调出仓库</label></div>
              <div class="ant-form-item-control">
                <div class="ant-select">
                  <span class="ant-select-selection-item" title="华南总仓">华南总仓<span class="ant-select-selection-item-remove">×</span></span>
                </div>
              </div>
            </div>
            <div class="ant-form-item">
              <div class="ant-form-item-label"><label>加急出库</label></div>
              <div class="ant-form-item-control">
                <button type="button" role="switch" class="ant-switch ant-switch-checked" aria-checked="true"></button>
              </div>
            </div>
          </div>
          <div class="ant-tabs-tabpane ant-tabs-tabpane-hidden">
            <input aria-label="未激活Ant字段" value="隐藏内容" />
          </div>
        </div>
      </div>

      <div class="layui-tab">
        <ul class="layui-tab-title">
          <li class="layui-this">按批次<i class="layui-icon layui-tab-close">ဆ</i></li>
          <li>按货位</li>
        </ul>
        <div class="layui-tab-content">
          <div class="layui-tab-item layui-show">
            <div class="layui-form-item">
              <label class="layui-form-label">运输方式</label>
              <div class="layui-input-block">
                <select name="shipType" style="display: none">
                  <option value="">请选择</option>
                  <option value="express" selected>顺丰冷链</option>
                </select>
                <div class="layui-unselect layui-form-select">
                  <dl><dd lay-value="" class="layui-select-tips">请选择</dd><dd lay-value="express" class="layui-this">顺丰冷链</dd></dl>
                </div>
              </div>
            </div>

            <div class="layui-form layui-border-box layui-table-view">
              <div class="layui-table-box">
                <div class="layui-table-header">
                  <table class="layui-table">
                    <thead>
                      <tr>
                        <th class="layui-table-col-special"><div class="layui-form-checkbox"></div></th>
                        <th>物料编码</th>
                        <th>调拨数量</th>
                      </tr>
                    </thead>
                  </table>
                </div>
                <div class="layui-table-body">
                  <table class="layui-table">
                    <tbody>
                      <tr>
                        <td class="layui-table-col-special"><div class="layui-form-checkbox layui-form-checked"></div></td>
                        <td>SKU-9001</td>
                        <td>120</td>
                      </tr>
                    </tbody>
                  </table>
                </div>
                <div class="layui-table-fixed layui-table-fixed-l">
                  <table class="layui-table">
                    <tbody>
                      <tr>
                        <td class="layui-table-col-special"><div class="layui-form-checkbox layui-form-checked"></div></td>
                        <td>SKU-9001</td>
                      </tr>
                    </tbody>
                  </table>
                </div>
              </div>
            </div>

            <div class="layui-box layui-laypage">
              <span class="layui-laypage-count">共 15 条</span>
              <span class="layui-laypage-curr"><em>1</em></span>
              <a href="javascript:;" data-page="2">2</a>
              <span class="layui-laypage-limits">
                <select><option value="10" selected>10 条/页</option></select>
              </span>
            </div>
          </div>
          <div class="layui-tab-item">
            <button class="layui-btn">未激活Layui按钮</button>
          </div>
        </div>
      </div>
    `
    document.body.appendChild(container)

    const sensor = createSensor()
    const snap = sensor.snapshot(true)

    expect(snap.title).toBe('库存调拨管理')
    expect(snap.breadcrumbs).toEqual(['仓储中心', '库存调拨'])
    expect(snap.tabs).toEqual(['调出单 (当前)', '调入单 (禁用)', '按批次 (当前)', '按货位'])
    expect(snap.fields).toEqual(['调出仓库', '加急出库', '运输方式'])
    expect(snap.formValues).toEqual(['调出仓库: 华南总仓', '加急出库: 是', '运输方式: 顺丰冷链'])
    expect(snap.columns).toEqual(['物料编码', '调拨数量'])
    // Fixed table clone must not double-count selectedCount or rows
    expect(snap.selectedCount).toBe(1)
    expect(snap.selectedRows).toEqual(['物料编码: SKU-9001 | 调拨数量: 120'])
    expect(snap.pagination).toBe('第 1/2 页，共 15 条，10 条/页')
    expect(snap.actions).toBeUndefined()
  })

  it('scopes observation to the topmost active dialog while excluding background page controls', () => {
    const wrapper = document.createElement('div')
    wrapper.innerHTML = `
      <main>
        <h1>客户档案管理</h1>
        <nav aria-label="breadcrumb"><ol><li>CRM</li><li>客户档案</li></ol></nav>
        <input aria-label="背景筛选客户" value="背景值不应泄露" />
        <button type="button">背景导出按钮</button>
        <table>
          <thead><tr><th>背景列A</th><th>背景列B</th></tr></thead>
          <tbody><tr><td>BG-1</td><td>BG-2</td></tr></tbody>
        </table>
      </main>

      <div class="el-overlay" style="display: none">
        <div class="el-dialog" role="dialog">
          <span class="el-dialog__title">已关闭的旧弹窗</span>
          <button type="button">旧弹窗按钮</button>
        </div>
      </div>

      <div class="el-overlay" style="z-index: 2001">
        <div class="el-dialog" role="dialog" aria-modal="true">
          <div class="el-dialog__header">
            <span class="el-dialog__title">底层编辑客户</span>
          </div>
          <div class="el-dialog__body">
            <input aria-label="底层弹窗字段" value="底层值" />
            <button type="button">底层保存</button>
          </div>
        </div>
      </div>

      <div class="el-overlay" style="z-index: 2050">
        <div class="el-message-box" role="alertdialog" aria-modal="true">
          <div class="el-message-box__header">
            <div class="el-message-box__title">确认提交变更</div>
            <button type="button" class="el-message-box__headerbtn" aria-label="Close">×</button>
          </div>
          <div class="el-message-box__content">
            <label>审批备注 <input value="客户信用额度上调" /></label>
          </div>
          <div class="el-message-box__btns">
            <button type="button" class="el-button">取消</button>
            <button type="button" class="el-button el-button--primary">确认提交</button>
          </div>
        </div>
      </div>

      <div class="el-message el-message--warning">
        <p class="el-message__content">该客户存在 1 笔待核销应收款</p>
      </div>
    `
    document.body.appendChild(wrapper)

    const sensor = createSensor()
    const snap = sensor.snapshot(true)

    expect(snap.title).toBe('客户档案管理')
    expect(snap.breadcrumbs).toEqual(['CRM', '客户档案'])
    expect(snap.dialog).toBe('确认提交变更')
    expect(snap.actions).toEqual(['取消', '确认提交'])
    expect(snap.fields).toEqual(['审批备注'])
    expect(snap.formValues).toEqual(['审批备注: 客户信用额度上调'])
    expect(snap.columns).toBeUndefined()
    expect(snap.visibleRows).toBeUndefined()
    expect(snap.alerts).toEqual(['该客户存在 1 笔待核销应收款'])
  })

  it('excludes options.exclude chat subtree, [data-reachai-private] subtrees, sensitive fields, and textContent leaks', () => {
    chatRoot.innerHTML = `
      <div role="dialog" aria-label="ReachAI 助手">
        <div role="alert">正在连接助手服务</div>
        <input aria-label="助手输入框" value="帮我查一下本月采购额" />
        <button type="button">发送消息</button>
      </div>
    `

    const page = document.createElement('div')
    const sampleHeader = 'eyJ' + 'a'.repeat(17)
    const sampleBearer = [sampleHeader, 'b'.repeat(10), 'c'.repeat(9)].join('.')
    page.innerHTML = `
      <h1>
        财务结算单
        <span style="display: none">HIDDEN_TITLE_TOKEN</span>
        <span data-reachai-private>内部账套密钥</span>
        <script>window.__SECRET__ = '123'</script>
      </h1>

      <div data-reachai-private>
        <button type="button">私密审批动作</button>
        <label>私密备注 <input value="董事会机密" /></label>
        <div role="alert">私密告警</div>
      </div>

      <form class="login-form" aria-label="用户登录">
        <label>账号 <input name="username" value="admin_ceo" /></label>
        <label>密码 <input type="password" name="password" value="SuperSecret!123" /></label>
        <button type="submit">登录系统</button>
      </form>

      <form aria-label="结算信息">
        <label>
          结算科目
          <style>.hidden-css { color: red }</style>
          <span hidden>内部科目编码999</span>
          <select name="subject">
            <option value="1" selected>主营业务收入</option>
            <option value="2">其他业务收入</option>
          </select>
        </label>
        <label>API令牌 <input name="apiToken" value="tok_live_999888777666" /></label>
        <label>支付密码 <input type="text" class="el-input--password" name="payPwd" value="654321" /></label>
        <label>银行卡号 <input name="bankCardNumber" value="6222021234567890123" /></label>
        <label>身份证号 <input name="idCard" value="44030519900101123X" /></label>
        <label>员工薪资 <input name="baseSalary" value="58000" /></label>
        <label>收货备注 <input name="remark" value="联系人老张 13800138000 邮箱 zhang@corp.cn 详见 https://erp.corp.cn/order/9?token=my_secret_99" /></label>
      </form>

      <table>
        <thead>
          <tr>
            <th>单据号</th>
            <th>银行卡号</th>
            <th>联系信息</th>
            <th data-reachai-private>私密列</th>
          </tr>
        </thead>
        <tbody>
          <tr>
            <td>FIN-2026-09</td>
            <td>6228480012345678912</td>
            <td>电话 0755-88886666 / Bearer ${sampleBearer}</td>
            <td data-reachai-private>机密毛利 92%</td>
          </tr>
        </tbody>
      </table>
    `
    document.body.appendChild(page)

    const sensor = createSensor()

    // Trigger interactions inside excluded chat, private subtree, and sensitive fields
    chatRoot.querySelector('button')!.click()
    chatRoot.querySelector('input')!.dispatchEvent(new Event('focus'))
    page.querySelector<HTMLButtonElement>('[data-reachai-private] button')!.click()
    const pwdInput = page.querySelector('input[name="password"]') as HTMLInputElement
    pwdInput.dispatchEvent(new Event('focus'))
    pwdInput.dispatchEvent(new Event('change', { bubbles: true }))
    const tokenInput = page.querySelector('input[name="apiToken"]') as HTMLInputElement
    tokenInput.dispatchEvent(new Event('focus'))
    tokenInput.dispatchEvent(new Event('change', { bubbles: true }))

    const snap = sensor.snapshot(true)
    const raw = JSON.stringify(snap)

    expect(snap.title).toBe('财务结算单')
    expect(snap.dialog).toBeUndefined()
    // Wrapping <label> around <select> must NOT leak <option> values into field name
    expect(snap.fields).toEqual(['结算科目', '收货备注'])
    expect(snap.columns).toEqual(['单据号', '联系信息'])
    expect(snap.recent).toBeUndefined()
    expect(snap.alerts).toBeUndefined()

    expect(snap.formValues).toEqual([
      '结算科目: 主营业务收入',
      '收货备注: 联系人老张 [PHONE] 邮箱 [EMAIL] 详见 [URL]',
    ])
    expect(snap.visibleRows).toEqual(['单据号: FIN-2026-09 | 联系信息: 电话 [PHONE] / [SECRET]'])

    // Verify zero leaks across entire serialized JSON
    for (const forbidden of [
      'ReachAI 助手',
      '正在连接助手服务',
      '帮我查一下本月采购额',
      '发送消息',
      'HIDDEN_TITLE_TOKEN',
      '内部账套密钥',
      '__SECRET__',
      '私密',
      '董事会机密',
      'admin_ceo',
      'SuperSecret',
      '内部科目编码999',
      '其他业务收入',
      'tok_live_',
      '654321',
      '6222021234567890123',
      '6228480012345678912',
      '44030519900101123X',
      '58000',
      '13800138000',
      '0755-88886666',
      'zhang@corp.cn',
      'https://erp.corp.cn',
      'my_secret_99',
      sampleHeader,
      sampleBearer,
      '机密毛利',
    ]) {
      expect(raw).not.toContain(forbidden)
    }
  })

  it('tracks recent click/select/change/submit/focus with TTL and maps table row interactions to column names', () => {
    const page = document.createElement('div')
    page.innerHTML = `
      <form id="filter-form" aria-label="订单筛选">
        <label for="cust-input">客户名称</label>
        <input id="cust-input" value="机密大客户A" />

        <label for="warehouse-select">发货仓库</label>
        <select id="warehouse-select">
          <option value="sz">深圳仓</option>
          <option value="sh" selected>上海仓</option>
        </select>

        <button type="button" id="query-btn">查询</button>
      </form>

      <div class="el-table">
        <div class="el-table__header-wrapper">
          <table class="el-table__header">
            <thead>
              <tr>
                <th>订单编号</th>
                <th>客户全称</th>
                <th>订单金额</th>
              </tr>
            </thead>
          </table>
        </div>
        <div class="el-table__body-wrapper">
          <table class="el-table__body">
            <tbody>
              <tr class="el-table__row">
                <td><a href="javascript:;" id="order-link">SO-20269999</a></td>
                <td id="customer-cell">华为终端有限公司</td>
                <td><input id="inline-amount" value="98500.00" /></td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    `
    document.body.appendChild(page)

    const sensor = createSensor()

    const custInput = document.getElementById('cust-input') as HTMLInputElement
    const warehouseSelect = document.getElementById('warehouse-select') as HTMLSelectElement
    const queryBtn = document.getElementById('query-btn') as HTMLButtonElement
    const filterForm = document.getElementById('filter-form') as HTMLFormElement
    const orderLink = document.getElementById('order-link') as HTMLAnchorElement
    const customerCell = document.getElementById('customer-cell') as HTMLTableCellElement
    const inlineAmount = document.getElementById('inline-amount') as HTMLInputElement

    custInput.dispatchEvent(new Event('focus'))
    custInput.dispatchEvent(new Event('change', { bubbles: true }))
    custInput.dispatchEvent(new Event('select', { bubbles: true }))
    warehouseSelect.dispatchEvent(new Event('change', { bubbles: true }))
    queryBtn.click()
    filterForm.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }))

    // Table body row interactions must record column names, never cell values
    orderLink.click()
    customerCell.click()
    inlineAmount.dispatchEvent(new Event('focus'))
    inlineAmount.dispatchEvent(new Event('change', { bubbles: true }))

    const snap = sensor.snapshot()
    const recent = snap.recent || []
    expect(recent).toEqual([
      '选择: 客户名称',
      '选择: 发货仓库',
      '点击: 查询',
      '提交: 订单筛选',
      '点击: 订单编号',
      '点击: 客户全称',
      '聚焦: 订单金额',
      '修改: 订单金额',
    ])

    const recentText = JSON.stringify(recent)
    expect(recentText).not.toContain('机密大客户A')
    expect(recentText).not.toContain('上海仓')
    expect(recentText).not.toContain('SO-20269999')
    expect(recentText).not.toContain('华为终端有限公司')
    expect(recentText).not.toContain('98500')

    // Advance past recent TTL (60s) -> expired
    vi.advanceTimersByTime(61_000)
    expect(sensor.snapshot().recent).toBeUndefined()
  })

  it('retains short-lived validation alerts with raw-value scrubbing and clears on TTL, SPA route changes, and reset without modifying window.history', async () => {
    const origPushState = window.history.pushState
    const origReplaceState = window.history.replaceState

    const page = document.createElement('div')
    page.innerHTML = `
      <form>
        <div class="el-form-item">
          <label class="el-form-item__label">采购数量</label>
          <input id="qty-input" value="INVALID_QTY_77" />
        </div>
        <button type="button" id="save-btn">保存</button>
      </form>
    `
    document.body.appendChild(page)

    const sensor = createSensor()

    // Confirm window.history was NOT monkey-patched
    expect(window.history.pushState).toBe(origPushState)
    expect(window.history.replaceState).toBe(origReplaceState)

    // 1. HTML5 invalid event with echoed input value
    const qtyInput = document.getElementById('qty-input') as HTMLInputElement
    Object.defineProperty(qtyInput, 'validationMessage', {
      configurable: true,
      value: '值 INVALID_QTY_77 必须是正整数',
    })
    qtyInput.dispatchEvent(new Event('invalid'))

    // 2. Ephemeral toast message that auto-dismisses after 2 seconds
    const toast = document.createElement('div')
    toast.className = 'el-message el-message--error'
    toast.innerHTML = `<p class="el-message__content">接口 https://erp.local/api/save 校验失败：库存不足</p>`
    document.body.appendChild(toast)
    await flushMicrotasks()

    vi.advanceTimersByTime(2_000)
    toast.remove()

    // Still present at t = +2s with echoed value and URL redacted
    const snapAfterDismiss = sensor.snapshot()
    expect(snapAfterDismiss.alerts).toEqual([
      '采购数量: 值 [输入值] 必须是正整数',
      '接口 [URL] 校验失败：库存不足',
    ])

    // Expires after validation alert TTL (15s)
    vi.advanceTimersByTime(14_000)
    expect(sensor.snapshot().alerts).toBeUndefined()

    // Record fresh action & validation alert, then verify SPA route change clearing:
    // (a) pushState without patching window.history
    ;(document.getElementById('save-btn') as HTMLButtonElement).click()
    qtyInput.dispatchEvent(new Event('invalid'))
    expect(sensor.snapshot().recent).toEqual(['点击: 保存'])
    expect(sensor.snapshot().alerts).toHaveLength(1)

    window.history.pushState({}, '', '/erp/sale/orders')
    expect(sensor.snapshot().recent).toBeUndefined()
    expect(sensor.snapshot().alerts).toBeUndefined()

    // (b) hashchange
    ;(document.getElementById('save-btn') as HTMLButtonElement).click()
    qtyInput.dispatchEvent(new Event('invalid'))
    expect(sensor.snapshot().recent).toHaveLength(1)
    window.location.hash = '#/detail'
    window.dispatchEvent(new Event('hashchange'))
    expect(sensor.snapshot().recent).toBeUndefined()
    expect(sensor.snapshot().alerts).toBeUndefined()

    // (c) browser back/popstate
    ;(document.getElementById('save-btn') as HTMLButtonElement).click()
    qtyInput.dispatchEvent(new Event('invalid'))
    expect(sensor.snapshot().recent).toHaveLength(1)
    window.dispatchEvent(new PopStateEvent('popstate'))
    expect(sensor.snapshot().recent).toBeUndefined()
    expect(sensor.snapshot().alerts).toBeUndefined()

    // (d) explicit reset()
    ;(document.getElementById('save-btn') as HTMLButtonElement).click()
    qtyInput.dispatchEvent(new Event('invalid'))
    sensor.reset()
    expect(sensor.snapshot().recent).toBeUndefined()
    expect(sensor.snapshot().alerts).toBeUndefined()

    expect(window.history.pushState).toBe(origPushState)
    expect(window.history.replaceState).toBe(origReplaceState)
  })

  it('tears down all event listeners and observers on destroy and guards SSR safely', () => {
    const removeDocSpy = vi.spyOn(document, 'removeEventListener')
    const removeWinSpy = vi.spyOn(window, 'removeEventListener')

    const btn = document.createElement('button')
    btn.textContent = '提交审批'
    document.body.appendChild(btn)

    const sensor = createSensor()
    btn.click()
    expect(sensor.snapshot().recent).toEqual(['点击: 提交审批'])

    sensor.destroy()
    expect(removeDocSpy).toHaveBeenCalledWith('click', expect.any(Function), true)
    expect(removeDocSpy).toHaveBeenCalledWith('change', expect.any(Function), true)
    expect(removeDocSpy).toHaveBeenCalledWith('select', expect.any(Function), true)
    expect(removeDocSpy).toHaveBeenCalledWith('submit', expect.any(Function), true)
    expect(removeDocSpy).toHaveBeenCalledWith('focus', expect.any(Function), true)
    expect(removeDocSpy).toHaveBeenCalledWith('focusin', expect.any(Function), true)
    expect(removeDocSpy).toHaveBeenCalledWith('invalid', expect.any(Function), true)
    expect(removeWinSpy).toHaveBeenCalledWith('popstate', expect.any(Function))
    expect(removeWinSpy).toHaveBeenCalledWith('hashchange', expect.any(Function))

    btn.click()
    expect(sensor.snapshot()).toEqual({ version: 1 })

    // Calling destroy() again is a safe no-op
    expect(() => sensor.destroy()).not.toThrow()

    // SSR guard when window/document are unavailable
    vi.stubGlobal('window', undefined)
    vi.stubGlobal('document', undefined)
    const ssrSensor = createPageAwareness({ exclude: () => false })
    expect(ssrSensor.snapshot(true)).toEqual({ version: 1 })
    expect(() => ssrSensor.reset()).not.toThrow()
    expect(() => ssrSensor.destroy()).not.toThrow()
  })

  it('treats traditional ERP key-value layout tables as form fields rather than data tables', () => {
    const layoutForm = document.createElement('div')
    layoutForm.innerHTML = `
      <h1>采购申请单详情</h1>
      <table class="form-layout-table">
        <tbody>
          <tr>
            <th>申请部门</th>
            <td><input value="研发一部" /></td>
            <th>预算编码</th>
            <td><input value="BG-2026-RD01" /></td>
          </tr>
        </tbody>
      </table>
    `
    document.body.appendChild(layoutForm)

    const sensor = createSensor()
    const snap = sensor.snapshot(true)

    expect(snap.columns).toBeUndefined()
    expect(snap.visibleRows).toBeUndefined()
    expect(snap.fields).toEqual(['申请部门', '预算编码'])
    expect(snap.formValues).toEqual(['申请部门: 研发一部', '预算编码: BG-2026-RD01'])
  })

  it('caps large DOM traversal, clamps summary <=100 and detail <=240 strings, and enforces total JSON <=8000 chars', () => {
    const longTitle = `超长业务单据标题_${'甲乙丙丁戊己庚辛壬癸'.repeat(15)}`
    const longFieldValue = `详细备注说明_${'这是一段非常长的采购合同交付与质检补充条款内容'.repeat(15)}`

    const root = document.createElement('div')
    const h1 = document.createElement('h1')
    h1.textContent = longTitle
    root.appendChild(h1)

    // Add 35 editable fields with very long labels & values + 20 wide selected table rows to exceed 8000 chars before trimming
    const form = document.createElement('form')
    for (let i = 1; i <= 35; i += 1) {
      const label = document.createElement('label')
      label.textContent = `业务扩展字段_${i}_${'说明文字'.repeat(28)}`
      const input = document.createElement('input')
      input.value = `${longFieldValue}_${i}`
      label.appendChild(input)
      form.appendChild(label)
    }
    root.appendChild(form)

    const table = document.createElement('table')
    const thead = document.createElement('thead')
    const headTr = document.createElement('tr')
    const selTh = document.createElement('th')
    selTh.innerHTML = '<input type="checkbox" />'
    headTr.appendChild(selTh)
    for (let c = 1; c <= 12; c += 1) {
      const th = document.createElement('th')
      th.textContent = `列标题_${c}_${'字段名'.repeat(35)}`
      headTr.appendChild(th)
    }
    thead.appendChild(headTr)
    table.appendChild(thead)

    const tbody = document.createElement('tbody')
    for (let r = 1; r <= 20; r += 1) {
      const tr = document.createElement('tr')
      const selTd = document.createElement('td')
      selTd.innerHTML = '<input type="checkbox" checked />'
      tr.appendChild(selTd)
      for (let c = 1; c <= 12; c += 1) {
        const td = document.createElement('td')
        td.textContent = `行${r}列${c}_${'业务明细数据内容描述'.repeat(5)}`
        tr.appendChild(td)
      }
      tbody.appendChild(tr)
    }
    table.appendChild(tbody)
    root.appendChild(table)

    // Append 2,000 extra DOM nodes to verify large-DOM cap
    const filler = document.createElement('div')
    for (let k = 0; k < 2000; k += 1) {
      const span = document.createElement('span')
      span.textContent = `节点${k}`
      filler.appendChild(span)
    }
    root.appendChild(filler)
    document.body.appendChild(root)

    const sensor = createSensor()
    const snap = sensor.snapshot(true)
    const json = JSON.stringify(snap)

    expect(snap.truncated).toBe(true)
    expect(json.length).toBeLessThanOrEqual(8000)

    if (snap.title) expect(snap.title.length).toBeLessThanOrEqual(100)
    for (const item of snap.fields || []) expect(item.length).toBeLessThanOrEqual(100)
    for (const item of snap.columns || []) expect(item.length).toBeLessThanOrEqual(100)
    for (const item of snap.actions || []) expect(item.length).toBeLessThanOrEqual(100)
    for (const item of snap.alerts || []) expect(item.length).toBeLessThanOrEqual(100)
    for (const item of snap.recent || []) expect(item.length).toBeLessThanOrEqual(100)
    for (const item of snap.formValues || []) expect(item.length).toBeLessThanOrEqual(240)
    for (const item of snap.selectedRows || []) expect(item.length).toBeLessThanOrEqual(240)
    for (const item of snap.visibleRows || []) expect(item.length).toBeLessThanOrEqual(240)
  })
})
