<template>
  <div class="sdk-access-page project-workbench-page workbench-page--list" :class="[theme === 'dark' ? 'is-dark-skin' : 'is-light-skin', { 'sdk-access-page--ai': accessMode === 'ai-coding' }]">
    <span class="page-ambient-center" aria-hidden="true" />
    <Teleport v-if="route.meta?.breadcrumbActions && project && isSdkBackedProject && !loadError && !showResourceAction" defer to="#breadcrumb-actions">
      <div class="sdk-context-actions">
        <LiquidGlassButton link source="wallpaper" :icon="FolderOpened" @click="goToResources">业务资源管理</LiquidGlassButton>
      </div>
    </Teleport>
    <PageHeader
      variant="workbench"
      domain="project"
      presentation="plain"
      title="项目接入工作台"
      :description="accessMode === 'manual' ? '安装 SDK，验证服务连接。按需配置身份、网关和嵌入对话。' : undefined"
      :action-presentation="accessMode === 'manual' ? 'dock' : 'inline'"
    >
      <template #meta>
        <span v-if="project?.name && project.name !== projectCode">{{ project.name }} · </span>
        <span>{{ project?.projectCode || projectCode }}</span>
        <LiquidGlassSelect v-if="accessMode === 'manual'" v-model="sdkLanguage" class="sdk-language-picker" aria-label="业务系统语言" dropdown-title="业务系统语言">
          <el-option v-for="option in sdkAccessLanguageOptions" :key="option.value" v-bind="option" />
        </LiquidGlassSelect>
        <span v-else-if="detectedSdkLanguageLabel" class="sdk-detected-language">· {{ detectedSdkLanguageLabel }}</span>
      </template>
      <template #mode>
        <div v-if="!projectMissing && !loadError && (!project || isSdkBackedProject)" class="sdk-header-controls">
          <HeaderModeSwitch
            v-model="accessMode"
            :options="accessModeOptions"
            aria-label="SDK 接入方式"
          />
        </div>
      </template>
      <template v-if="grantProject" #actions>
        <LiquidGlassDropdown source="wallpaper" trigger="click" placement="bottom-end" @command="openResourceGrants()">
          <LiquidGlassButton source="wallpaper" link title="管理 SDK 资源授权">
            高级开发 <el-icon class="el-icon--right"><ArrowDown /></el-icon>
          </LiquidGlassButton>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="grants" :icon="Key">SDK 资源授权{{ canWriteProject ? '' : '（只读）' }}</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </LiquidGlassDropdown>
      </template>
    </PageHeader>

    <LiquidGlassNotice
      v-if="project && !isSdkBackedProject"
      class="page-alert"
      type="warning"
      title="当前项目不是 SDK 接入项目"
      description="项目接入工作台仅适用于 SDK 接入或混合接入项目。OpenAPI / HTTP API 项目请前往「业务资源管理」导入与管理 HTTP API，或前往「AI 改造记录」跟进接口改造。"
    >
      <template #actions>
        <LiquidGlassButton
          size="small"
          type="primary"
          data-testid="non-sdk-go-http-import"
          @click="goToHttpApiResources"
        >业务资源管理 · 导入 HTTP API</LiquidGlassButton>
        <LiquidGlassButton
          size="small"
          data-testid="non-sdk-go-retrofit-records"
          @click="goToRetrofitRecords"
        >AI 改造记录</LiquidGlassButton>
      </template>
    </LiquidGlassNotice>

    <ProjectRouteMissingState
      v-if="projectMissing"
      :project-code="projectCode"
    />

    <ProjectWorkbenchLoadErrorState
      v-else-if="loadError"
      title="项目接入工作台加载失败"
      :message="loadError"
      :loading="loading"
      @retry="loadAll"
    />

    <main v-else-if="!project || isSdkBackedProject" class="access-workbench">
      <section v-show="accessMode === 'manual'" class="manual-access-pane wizard-shell">
        <section class="step-progress access-progress--refined" aria-label="SDK 接入步骤">
          <div class="access-progress">
            <span>
              基础接入
              <strong>{{ completedStepCount }}/{{ requiredStepCount }}</strong>
              项已核对
            </span>
            <div class="access-progress-track" aria-hidden="true">
              <i :style="{ width: `${completedPercent}%` }" />
            </div>
          </div>
          <button
            v-for="step in steps"
            :key="step.key"
            class="progress-step"
            :class="{ active: activeStep === step.key, done: step.done }"
            :aria-current="activeStep === step.key ? 'step' : undefined"
            type="button"
            @click="activeStep = step.key"
          >
            <span class="step-copy">
              <span class="step-title-line">
                <span class="step-number">{{ step.index }}</span>
                <strong>{{ step.title }}</strong>
              </span>
              <small>{{ step.status }}</small>
            </span>
            <el-icon v-if="activeStep === step.key" class="step-caret"><ArrowRight /></el-icon>
          </button>
        </section>

        <section class="stage-shell">
          <section class="focus-panel">
            <div class="step-screen">
              <div class="panel-head">
                <div>
                  <span class="step-kicker">步骤 {{ activeStepIndex + 1 }} / {{ steps.length }}</span>
                  <h2>{{ activeStepDetails.title }}</h2>
                  <p>{{ activeStepDetails.desc }}</p>
                </div>
              </div>

            <template v-if="activeStep === 'starter'">
            <section class="config-section">
              <h3>确认项目与注册凭据</h3>
              <dl class="credential-options">
                <div>
                  <dt>首次接入</dt>
                  <dd>从「项目管理 → 接入项目 → 手动接入」生成一次性接入令牌，按弹窗说明安装并启动。首次注册后，项目出现在列表中，后端从受保护的凭据存储继续启动。</dd>
                </div>
                <div>
                  <dt>已有项目</dt>
                  <dd>沿用原有凭据。需要配置静态 App Key 和 App Secret 时，从项目详情的「编辑」设置，并将 Secret 通过环境变量或密钥管理器交给业务后端。</dd>
                </div>
              </dl>
              <el-link :href="integrationGuideUrl" type="primary" target="_blank" rel="noopener noreferrer">查看系统接入文档</el-link>
            </section>
            <section class="config-section">
              <h3>安装当前技术栈的 SDK</h3>
              <p v-if="loading || selectedSdkLoading" role="status">正在读取 SDK 制品信息…</p>
              <LiquidGlassNotice v-else-if="!selectedSdkManifest" type="warning" source="backdrop"
                title="无法读取当前项目的 SDK 安装信息">
                <template #actions><LiquidGlassButton size="small" @click="loadAll">重新加载</LiquidGlassButton></template>
              </LiquidGlassNotice>
              <SdkArtifactInstall v-else :language="sdkLanguage" :artifacts="selectedSdkManifest.sdkArtifacts || []"
                :package-url="selectedSdkManifest.endpoints.skillPackageUrl" />
            </section>
            <template v-if="sdkLanguage === 'csharp'">
            <section class="config-section">
              <h3>配置业务服务</h3>
              <p>把以下配置加入业务项目的 appsettings.json。Enrollment Token 或已有项目凭据通过受保护的环境变量或密钥管理器提供，文件中不要保存密钥。</p>
              <CodeSnippetBlock variant="guide" title="appsettings.json" :code="csharpApplicationSnippet" @copy="copyText" />
              <p>使用一次性令牌时，须将 <code>CredentialFilePath</code> 替换为应用包外受保护的持久文件路径，也可通过 <code>ReachAI__CredentialFilePath</code> 提供。持久保存 ASP.NET Core Data Protection 密钥，并为运行账号限制文件和目录权限。</p>
              <p>令牌使用 <code>ReachAI__EnrollmentToken</code>，已有项目凭据使用 <code>ReachAI__AppKey</code> 和 <code>ReachAI__AppSecret</code>；注册地址必须从 ReachAI 服务端可达。</p>
            </section>
            <section class="config-section">
              <h3>注册 SDK 与身份桥</h3>
              <p>替换示例类型并实现从已登录业务会话解析员工，以及将受验证身份带入业务授权的适配器。业务系统继续执行数据权限与事务校验。</p>
              <CodeSnippetBlock variant="guide" title="Program.cs" :code="csharpStartupSnippet" @copy="copyText" />
            </section>
            </template>
            <template v-else-if="sdkLanguage === 'go'">
            <section class="config-section">
              <h3>配置业务服务和身份桥</h3>
              <p>项目凭据由后端安全保存，业务身份从可信登录态还原；业务系统继续校验角色、租户和数据权限。具体 API 和示例见源码包内 README。</p>
              <p>以下是初始化片段，请接入已有业务服务：监听后调用 sdk.Start(ctx)，退出时调用 sdk.Stop(ctx)，并按需实现身份桥。</p>
              <CodeSnippetBlock variant="guide" title="Go net/http 接入示例" :code="goStartupSnippet" @copy="copyText" />
            </section>
            </template>
            <template v-else-if="sdkLanguage === 'python'">
            <section class="config-section">
              <h3>配置业务服务和身份桥</h3>
              <p>将业务登录态与项目凭据交由服务端处理；保留业务系统自己的权限、租户与事务校验。不要将项目密钥放入浏览器或代码仓库。</p>
              <CodeSnippetBlock variant="guide" title="FastAPI 接入示例" :code="pythonStartupSnippet" @copy="copyText" />
            </section>
            </template>
            <template v-else-if="sdkLanguage === 'php'">
            <section class="config-section">
              <h3>配置业务服务和身份桥</h3>
              <p>PHP-FPM 没有常驻后台：请求只处理 /reachai/* 三个接口，注册和心跳由命令行完成（cron 每分钟一次，或常驻 heartbeat --loop）。员工身份只从业务登录会话取得，业务系统继续校验角色、租户和数据权限。Laravel / ThinkPHP 的接法见 SDK 包内 README。</p>
              <CodeSnippetBlock variant="guide" title="reachai.php（原生 PHP 接入示例）" :code="phpStartupSnippet" @copy="copyText" />
              <CodeSnippetBlock variant="guide" title="注册与心跳" :code="phpLifecycleSnippet" @copy="copyText" />
            </section>
            </template>
            <template v-else-if="sdkLanguage === 'node'">
            <section class="config-section">
              <h3>配置业务服务和身份桥</h3>
              <p>从业务服务的可信登录态取得用户，并在服务端校验权限、租户和数据范围。不要将项目密钥放入浏览器或代码仓库。</p>
              <CodeSnippetBlock variant="guide" title="Express 接入示例" :code="nodeStartupSnippet" @copy="copyText" />
            </section>
            </template>
            <template v-else>
            <section class="config-section">
              <h3>配置文件（application.yml）</h3>
              <p>已经通过接入令牌注册的项目继续使用受保护的凭据存储。使用静态凭据的项目可用以下配置，并按需用隐藏输入脚本设置当前 Windows 用户环境变量。</p>
              <CodeSnippetBlock
                variant="guide"
                title="application.yml"
                :code="starterApplicationSnippet"
                :highlighted-code="highlightedStarterApplicationSnippet"
                @copy="copyText"
              />
              <CodeSnippetBlock
                v-if="registrySecretSetupSnippet"
                variant="guide"
                title="PowerShell · 隐藏输入 Secret"
                :code="registrySecretSetupSnippet"
                @copy="copyText"
              />
            </section>

            </template>
            <section v-if="sdkLanguage === 'java'" class="config-section">
              <h3>高级开发 · 按需调用平台资源与工作流</h3>
              <p>在业务服务中注入 Starter 自动装配的 <code>ReachAiClient</code>。直接调用模型或知识库时，在「高级开发 → SDK 资源授权」为别名启用「业务代码直调」。控制台配置的 Agent 无需这项授权。已发布的工作流按流程编码调用。</p>
              <LiquidGlassButton v-if="grantProject" link type="primary" @click="openResourceGrants(undefined, 'direct')">
                {{ canWriteProject ? '配置' : '查看' }} SDK 资源授权
              </LiquidGlassButton>
              <CodeSnippetBlock variant="guide" title="Java · 注入 ReachAiClient 统一调用" :code="javaUnifiedClientSnippet" @copy="copyText" />
            </section>
            <p v-if="sdkLanguage === 'node' || sdkLanguage === 'go'">仅在新项目已确认完整清单为空时，设置 REACHAI_CONFIRMED_EMPTY=true 以便启动。已有项目沿用原声明，切勿用空清单覆盖。</p>
            <p v-if="sdkLanguage === 'python'">onboarding=True 仅用于尚无声明的新项目。已有项目保留原挂载方式。</p>
            <el-checkbox v-model="manualChecks.starter">我已完成 SDK 引入与配置</el-checkbox>
            </template>

            <template v-else-if="activeStep === 'identity'">
            <section class="config-section">
              <h3>让业务方法以正确身份执行</h3>
              <p v-if="sdkLanguage === 'java'">在业务后端注册 <code>ReachAiSecurityContextBridge</code> Bean。SDK 验证调用后，由身份桥将用户、租户和角色绑定到原有业务上下文，执行现有权限与数据范围校验，调用结束后恢复上下文。</p>
              <p v-else>接入所选 SDK 的业务身份桥，用 SDK 已验证的调用身份还原用户、租户与权限上下文。让现有业务方法继续执行授权与数据范围校验。</p>
              <el-link :href="sdkGuideUrl" type="primary" target="_blank" rel="noopener noreferrer">查看业务调用身份桥</el-link>
            </section>
            <section class="config-section">
              <h3>为已登录用户签发对话令牌</h3>
              <p v-if="sdkLanguage === 'java'">需要页面对话时，注册 <code>ReachAiEmbedPrincipalResolver</code> Bean，从已验证的业务登录态解析项目内唯一用户标识与角色。Starter 会提供 <code>POST /reachai/embed/token</code>，用于服务端换取短期 Embed Token。</p>
              <p v-else>需要页面对话时，实现所选 SDK 的登录用户解析器，从已验证的登录态解析项目内唯一用户标识与角色，并挂载 SDK 的 <code>POST /reachai/embed/token</code>。</p>
              <p>在业务后端建立可信身份，浏览器仅传页面上下文。需要退出即失效时，绑定业务会话并在退出时由后端通知 ReachAI 撤销。</p>
              <el-link :href="embedGuideUrl" type="primary" target="_blank" rel="noopener noreferrer">查看登录态、令牌与退出处理</el-link>
            </section>
            <el-checkbox v-model="manualChecks.identity">我已接通本次接入所需的业务身份</el-checkbox>
            </template>

            <template v-else-if="activeStep === 'gateway'">
            <section class="config-section">
              <h3>ReachAI 服务端调用业务 SDK</h3>
              <p>让 ReachAI 服务端可访问业务后端地址与 Context Path。将 <code>/reachai/registry/**</code> 和 <code>/reachai/capabilities/**</code> 转发到业务服务，保留签名与调用令牌，使用 SDK 的验签链。将签名回调与业务用户的登录、JWT 和 CSRF 校验分开。</p>
            </section>
            <section class="config-section">
              <h3>浏览器获取令牌并发起对话</h3>
              <p><code>POST /reachai/embed/token</code> 走业务登录与 CSRF 防护。若经过业务网关代理对话，将 <code>/api/reachai/embed/**</code> 转发到平台 <code>/api/embed/**</code>，跳过业务 JWT 解析并原样透传 Embed Token 的 Authorization 头。</p>
              <el-form label-position="top" class="inline-form" novalidate>
                <el-form-item label="对话代理地址">
                  <el-input v-model="gatewayBaseUrl" placeholder="例如 https://erp.example.com" />
                </el-form-item>
              </el-form>
              <p>此地址用于生成页面示例。留空时浏览器直接请求 ReachAI，对话令牌仍从业务系统获取。</p>
              <CodeSnippetBlock
                v-if="sdkLanguage === 'java'"
                variant="guide"
                title="Spring Cloud Gateway · 路由示例"
                :code="gatewaySnippet"
                :highlighted-code="highlightedGatewaySnippet"
                @copy="copyText"
              />
              <p v-if="sdkLanguage === 'java'">将示例合入现有路由，替换实际业务上游。使用网关前缀或 Context Path 时，核对实际转发路径。安全链按本项目使用的认证框架配置。</p>
            </section>
            <el-checkbox v-model="manualChecks.gateway">我已配置本次接入所需的路径和鉴权规则</el-checkbox>
            </template>

            <template v-else-if="activeStep === 'backend-check'">
            <section class="config-section">
              <h3>1. 构建并启动业务服务</h3>
              <p>使用注入了注册凭据的业务环境启动服务。点击下方「刷新平台自检」，核对所选语言的注册凭据和在线实例。</p>
              <div class="check-list">
                <div v-for="item in backendChecks" :key="item.label" class="check-row" :class="item.status">
                  <el-icon><component :is="item.icon" /></el-icon>
                  <span>
                    <strong>{{ item.label }}</strong>
                    <small>{{ item.desc }}</small>
                  </span>
                </div>
              </div>
            </section>
            <section class="config-section">
              <h3>2. 验证服务连接</h3>
              <p>核对项目注册和实例心跳。在线仅表示实例能联系平台，回调与业务调用还需单独验证。</p>
              <LiquidGlassButton v-if="canWriteProject" type="primary" :loading="checking" @click="runCheck">刷新平台自检</LiquidGlassButton>
              <p v-else>请由有项目写权限的成员执行自检。</p>
            </section>
            <div v-if="manualSdkCheck" class="check-result" aria-live="polite">
              <div class="result-head" :class="manualSdkCheck.status.toLowerCase()">
                <strong>项目 SDK 自检 · {{ statusLabel(manualSdkCheck.status) }}</strong>
                <span>{{ projectCode }}</span>
              </div>
              <div class="result-list">
                <div v-for="item in manualSdkCheck.checks" :key="item.key" class="result-row" :class="item.status.toLowerCase()">
                  <span class="result-status">{{ statusLabel(item.status) }}</span>
                  <span>
                    <strong>{{ item.label }}</strong>
                    <small>{{ item.message }}</small>
                    <em v-if="item.evidence">{{ item.evidence }}</em>
                  </span>
                </div>
              </div>
            </div>
            <p v-if="!canConfirmConnection && !manualChecks.connection">项目自检通过且所选语言实例在线后，可确认服务连接。</p>
            <el-checkbox v-model="manualChecks.connection" :disabled="!canConfirmConnection && !manualChecks.connection">我已核对项目注册和所选语言的实例心跳</el-checkbox>
            </template>

            <template v-else-if="activeStep === 'frontend'">
            <section class="config-section">
              <h3>1. 准备 Agent 与来源授权</h3>
              <p>需要在业务页面嵌入助手时，在 Agent 管理发布并关联本项目的 Agent，配置页面来源，将实际使用的 Agent 标识填入示例。</p>
            </section>
            <section class="config-section">
              <h3>2. 安装 Embed Chat SDK</h3>
              <template v-if="onboardingPackageUrl && embedSdkInstallSnippet">
                <el-link :href="onboardingPackageUrl" :icon="Download" type="primary" download>下载接入工具包</el-link>
                <p>解压后，在业务前端的 package.json 所在目录运行安装命令，将 <code>{skillExtractDir}</code> 替换为解压目录。</p>
                <CodeSnippetBlock variant="guide" title="Node.js · 安装 Embed Chat SDK" :code="embedSdkInstallSnippet" @copy="copyText" />
              </template>
              <p v-else>平台暂未提供 Embed Chat SDK 安装信息，请联系管理员核对分发制品后重新打开工作台。</p>
            </section>
            <section class="config-section">
              <h3>3. 在登录后的页面挂载对话</h3>
              <p>在宿主页面添加 <code>&lt;div id="reachai-chat"&gt;&lt;/div&gt;</code>，通过页面桥传递当前路由和页面实例标识。登录后测试收发消息，退出时确认对话已销毁。业务系统使用自定义 Broker 时，按实际路径、认证和请求格式适配。</p>
              <el-form label-position="top" class="inline-form" novalidate>
                <el-form-item label="Token Broker">
                  <el-input v-model="embedTokenPath" placeholder="/reachai/embed/token" />
                </el-form-item>
              </el-form>
              <CodeSnippetBlock
                variant="guide"
                title="业务页面 · Embed Chat"
                :code="frontendSnippet"
                :highlighted-code="highlightedFrontendSnippet"
                @copy="copyText"
              />
              <el-link :href="embedGuideUrl" type="primary" target="_blank" rel="noopener noreferrer">查看对话框和页面桥配置说明</el-link>
              <p v-if="businessPageUrl"><el-link :href="businessPageUrl" type="primary" target="_blank" rel="noopener noreferrer">打开业务系统</el-link></p>
            </section>
            <el-checkbox v-model="manualChecks.frontend">我已在登录后的业务页面挂载对话</el-checkbox>
            </template>
            </div>
        </section>

        <footer class="wizard-footer">
          <span class="footer-actions">
            <el-button :disabled="activeStepIndex === 0" @click="goPrev">上一步</el-button>
            <el-button v-if="activeStepIndex < steps.length - 1" type="primary" @click="goNext">下一步</el-button>
            <el-button v-else type="primary" @click="goToResources">前往业务资源管理</el-button>
          </span>
          </footer>
        </section>
      </section>

      <section v-show="accessMode === 'ai-coding'" class="ai-coding-access-pane">
        <section
          class="ai-task-overview"
          :class="{ 'ai-task-overview--no-actions': !showOverviewActions }"
          :data-state="businessConnectionState"
        >
          <div class="ai-task-overview__content" role="status">
            <span class="ai-task-overview__eyebrow" :data-state="businessConnectionState">
              <i class="ai-task-overview__dot" aria-hidden="true" />
              <span>{{ overviewEyebrow }}</span>
            </span>
            <div class="ai-task-overview__headline">
              <h2>{{ overview.title }}</h2>
              <p v-if="overview.description">{{ overview.description }}</p>
            </div>
          </div>
          <div v-if="showOverviewActions" class="ai-task-overview__actions">
            <LiquidGlassButton v-if="showResourceAction" source="backdrop" type="primary" size="small" :icon="FolderOpened" @click="goToResources">前往业务资源管理</LiquidGlassButton>
            <LiquidGlassButton
              v-if="overview.action === 'check' || overview.action === 'start' || overview.action === 'resume'"
              source="backdrop"
              size="small"
              :type="showResourceAction ? 'default' : 'primary'"
              :icon="Refresh"
              :loading="checking"
              :disabled="!project"
              @click="handleRecheck"
            >{{ canWriteProject ? '重新检查' : '刷新记录' }}</LiquidGlassButton>
            <LiquidGlassButton
              v-else-if="overview.action === 'reload-task'"
              type="primary"
              size="small"
              :loading="taskLoading"
              @click="retryOnboardingTaskLoad"
            >重新加载任务</LiquidGlassButton>
            <LiquidGlassButton
              v-else-if="overview.action === 'task'"
              source="backdrop"
              type="primary"
              size="small"
              @click="openTaskGuidance"
            >{{ taskActionLabel }}</LiquidGlassButton>
            <LiquidGlassButton
              v-if="taskEntry === 'record' || (taskEntry === 'active' && overview.action !== 'task')"
              link
              size="small"
              :icon="Document"
              aria-haspopup="dialog"
              @click="openTaskEntry"
            >{{ taskEntry === 'active' ? taskActionLabel || '任务详情' : '任务记录' }}</LiquidGlassButton>
          </div>
        </section>

        <SdkAccessCapabilityBoard
          v-if="!loading"
          :connected-modules="connectedModules"
          :available-modules="availableModules"
          :active="accessMode === 'ai-coding'"
          @open-manual-step="openManualStepFromBoard"
          @navigate-action="handleCapabilityBoardNavigate"
        />

        <LiquidGlassNotice
          v-if="(aiTaskLoadError || taskRefreshFailed) && overview.action !== 'reload-task'"
          type="warning"
          :title="taskRefreshFailed ? '任务状态刷新失败，当前显示上次成功的数据。' : '暂时读不到 AI Coding 任务。'"
        >
          <template #actions>
            <LiquidGlassButton link :loading="taskLoading" @click="retryOnboardingTaskLoad">重试</LiquidGlassButton>
          </template>
        </LiquidGlassNotice>

      </section>
    </main>

    <AppDrawer
      v-model="taskDrawerVisible"
      :title="taskDrawerTitle"
      size="720px"
      class="ai-onboarding-task-drawer"
      @opened="focusTaskAction"
    >
      <template #header="{ titleId, titleClass }">
        <div class="ai-task-drawer-header">
          <h4 :id="titleId" :class="titleClass">{{ taskDrawerTitle }}</h4>
          <el-button
            :icon="Refresh"
            :loading="taskDrawerLoading"
            :disabled="taskRecordMode ? !taskRecordId : !currentOnboardingTaskDetail"
            @click="handleOnboardingTaskRefresh"
          >
            刷新
          </el-button>
        </div>
      </template>
      <LiquidGlassSelect
        v-if="(taskRecordMode || taskEntry === 'active') && onboardingTasks.length > 1"
        class="ai-task-record-selector"
        :model-value="taskRecordMode ? taskRecordId : onboardingTask?.taskId"
        :disabled="taskDrawerLoading"
        aria-label="选择接入任务记录"
        @update:model-value="selectTaskRecord"
      >
        <el-option
          v-for="task in onboardingTasks"
          :key="task.taskId"
          :value="task.taskId"
          :label="`${task.title} · ${formatDateTime(task.createdAt)}`"
        />
      </LiquidGlassSelect>
      <LiquidGlassNotice v-if="taskRecordMode && taskRecordLoadFailed" type="warning" title="暂时读不到任务记录，可以点「刷新」重试。" />
      <ul v-if="aiReportAvailable && taskDrawerDetail?.task.taskId === onboardingTask?.taskId" class="ai-progress-steps" role="list" aria-label="AI 接入结果">
        <li v-for="item in aiDisplaySteps" :key="item.stepKey" class="ai-progress-step">
          <div class="ai-progress-step__header">
            <strong>{{ item.title }}</strong>
            <span class="ai-check-status" :data-status="item.status">{{ accessStatusLabel(item.status) }}</span>
          </div>
          <p v-if="item.message" class="ai-workbench-note">{{ item.message }}</p>
        </li>
      </ul>
      <AiCodingTaskDetailPanel
        :detail="taskDrawerDetail"
        :loading="taskDrawerLoading"
        :busy="taskActionBusy"
        :read-only="taskRecordMode"
        @refresh="handleOnboardingTaskRefresh"
        @answer="handleOnboardingTaskAnswer"
        @reissue="handleOnboardingTaskReissue"
        @verify="handleOnboardingTaskVerification"
        @acceptance="handleOnboardingTaskAcceptance"
        @cancel="handleOnboardingTaskCancel"
      />
    </AppDrawer>
    <AiCodingWorkTask v-if="typeof route.query.workTask === 'string' && route.query.workTask && projectCode"
      :task-id="route.query.workTask" :project-code="projectCode" @changed="retryOnboardingTaskLoad" />
    <AiHandoffDialog v-model="claimDialogVisible" scenario="ai-coding-task"
      :context="{ taskId: onboardingClaim?.taskId, claimCode: onboardingClaim?.activationCode }" />
    <ProjectResourceGrantsDrawer
      v-if="grantProject"
      v-model="resourceGrantsDrawerVisible"
      :project-id="grantProject.id"
      :project-code="projectCode"
      :can-write="canWriteProject"
      :initial-usage="resourceGrantsUsage"
      :initial-model-alias="resourceGrantsModelAlias"
    />
  </div>
</template>

<script setup lang="ts">
import AiHandoffDialog from '@/components/ai-access/AiHandoffDialog.vue'
import { issueAiCodingHandoff } from '@/api/aiCodingTasks'
import type { AiCodingHandoffPackage } from '@/types/aiCodingTask'
import AppDrawer from '@/components/common/AppDrawer.vue'
import AiCodingTaskDetailPanel from '@/components/ai-coding/AiCodingTaskDetailPanel.vue'
import AiCodingWorkTask from '@/components/ai-coding/AiCodingWorkTask.vue'
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  FolderOpened,
  ArrowDown,
  ArrowRight,
  Document,
  Download,
  Key,
  Refresh,
} from '@element-plus/icons-vue'
import { useTheme } from '@/composables/useTheme'
import { useAiCodingTask } from '@/composables/useAiCodingTask'
import { aiCodingExecutionIsTerminal } from '@/utils/aiCodingPresentation'
import { normalizeBusinessPageUrl } from '@/utils/businessPageUrl'
import { formatDateTime } from '@/utils/dateTime'
import CodeSnippetBlock from '@/components/common/CodeSnippetBlock.vue'
import { LiquidGlassButton, LiquidGlassDropdown, LiquidGlassNotice, LiquidGlassSelect } from '@/components/common/liquid-glass'
import HeaderModeSwitch, { type HeaderModeOption } from '@/components/common/HeaderModeSwitch.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import ProjectRouteMissingState from '@/views/registry/components/ProjectRouteMissingState.vue'
import ProjectResourceGrantsDrawer from '@/views/registry/components/ProjectResourceGrantsDrawer.vue'
import ProjectWorkbenchLoadErrorState from '@/views/registry/components/ProjectWorkbenchLoadErrorState.vue'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { hasPlatformResourcePermission, PLATFORM_PERMISSION_READ, PLATFORM_PERMISSION_WRITE } from '@/auth/platformAccess'
import SdkArtifactInstall from '@/views/registry/components/SdkArtifactInstall.vue'
import SdkAccessCapabilityBoard from '@/views/registry/components/SdkAccessCapabilityBoard.vue'
import { useSdkAccessCapabilityModules } from '@/views/registry/composables/useSdkAccessCapabilityModules'
import { useSdkAccessWizardActions } from '@/views/registry/composables/useSdkAccessWizardActions'
import { useSdkAccessWizardData } from '@/views/registry/composables/useSdkAccessWizardData'
import { useSdkAccessWizardTaskRefresh } from '@/views/registry/composables/useSdkAccessWizardTaskRefresh'
import { useSdkAccessWizardNavigation } from '@/views/registry/composables/useSdkAccessWizardNavigation'
import { instanceMatchesSdkLanguage, useSdkAccessWizardProgress, type SdkAccessWizardStepKey } from '@/views/registry/composables/useSdkAccessWizardProgress'
import { useSdkAccessWizardSnippets } from '@/views/registry/composables/useSdkAccessWizardSnippets'
import { useSdkAccessWizardCsharpSnippets } from '@/views/registry/composables/useSdkAccessWizardCsharpSnippets'
import { useSdkAccessWizardPythonSnippets } from '@/views/registry/composables/useSdkAccessWizardPythonSnippets'
import { useSdkAccessWizardNodeSnippets } from '@/views/registry/composables/useSdkAccessWizardNodeSnippets'
import { useSdkAccessWizardGoSnippets } from '@/views/registry/composables/useSdkAccessWizardGoSnippets'
import { useSdkAccessWizardPhpSnippets } from '@/views/registry/composables/useSdkAccessWizardPhpSnippets'
import { useSdkAccessWizardLanguage } from '@/views/registry/composables/useSdkAccessWizardLanguage'
import { sdkAccessLanguageOptions, useSdkAccessWizardUiState } from '@/views/registry/composables/useSdkAccessWizardUiState'
import {
  aiAccessStepStatusLabel,
  embedGuideUrl,
  integrationGuideUrl,
  resolveSdkAccessOverview,
  resolveSdkTaskEntry,
  sdkAccessCheckStatusLabel,
  sdkGuideUrls,
} from '@/views/registry/sdkAccessWizardViewModel'
const { theme } = useTheme()
const route = useRoute()
const router = useRouter()
const javaUnifiedClientSnippet = `@Autowired
private ReachAiClient reachAi;

// 1. 将示例别名替换为本项目已启用「业务代码直调」的模型和知识库别名
String summary = reachAi.generate("order-summary", "归纳订单事实：" + orderSummary);
List<ReachAiResources.Evidence> docs = reachAi.searchKnowledge("return-policy", question, 5);

// 2. 触发本项目在 Studio 或代码中已发布的 Workflow
ReachWorkflowClient.WorkflowExecutionResult res = reachAi.runWorkflow(
    "order-refund-check",
    Collections.singletonMap("orderId", orderId));`

const resourceGrantsDrawerVisible = ref(false)
const resourceGrantsUsage = ref<'definitions' | 'direct'>('definitions')
const resourceGrantsModelAlias = ref('')

function openResourceGrants(payload?: { modelAlias?: string }, usage: 'definitions' | 'direct' = 'definitions') {
  if (!grantProject.value || (payload && !canWriteProject.value)) return
  resourceGrantsUsage.value = usage
  resourceGrantsModelAlias.value = payload?.modelAlias || ''
  resourceGrantsDrawerVisible.value = true
}

const accessModeOptions: HeaderModeOption[] = [
  { value: 'ai-coding', label: 'AI Coding 接入' },
  { value: 'manual', label: '手动接入' },
]

const {
  accessMode,
  sdkLanguage,
  activeStep,
  gatewayBaseUrl,
  embedTokenPath,
  manualChecks,
  resetManualChecks,
} = useSdkAccessWizardUiState()

const canWriteProject = computed(() => hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants, PLATFORM_PERMISSION_WRITE, 'PROJECT', null, String(route.params.projectCode || ''),
))
const {
  projectCode,
  project,
  instances,
  loading,
  projectMissing,
  loadError,
  aiTaskLoadError,
  checking,
  aiOnboardingManifest,
  onboardingTask,
  onboardingTasks,
  currentOnboardingTaskDetail,
  fullOnboardingTaskDetail,
  detectedSdkLanguage,
  effectiveSdkLanguage,
  aiDisplaySteps,
  aiReportAvailable,
  taskGuidance,
  taskRefreshFailed,
  instanceRefreshFailed,
  taskLoading,
  checkResult,
  isSdkBackedProject,
  businessConnectionState,
  projectSdkAccessState,
  loadAll,
  runCheck,
  refreshOnboardingTask,
  refreshOnboardingTaskInBackground,
  retryOnboardingTaskLoad,
  answerOnboardingQuestion,
  verifyOnboardingAcceptanceReadiness,
  finishOnboardingAcceptance,
  cancelOnboardingTask,
} = useSdkAccessWizardData({
  canCheck: canWriteProject,
  sdkLanguage,
  accessMode,
})

const grantProject = computed(() => {
  const current = project.value
  if (!platformSessionId.value || !current?.id || !isSdkBackedProject.value || !projectCode.value
      || current.projectCode !== projectCode.value || !hasPlatformResourcePermission(
        platformSessionUser.value?.permissionGrants, PLATFORM_PERMISSION_READ, 'PROJECT', null, projectCode.value,
      )) return null
  return current
})
watch([grantProject, platformSessionId, canWriteProject], () => {
  resourceGrantsDrawerVisible.value = false
}, { flush: 'sync' })
watch([grantProject, () => route.query.sdkResourceGrants], ([target, usage]) => {
  if (!target || usage !== 'direct') return
  openResourceGrants(undefined, 'direct')
  const query = { ...route.query }
  delete query.sdkResourceGrants
  void router.replace({ query, hash: route.hash })
}, { immediate: true })

const detectedSdkLanguageLabel = computed(() => sdkAccessLanguageOptions.find(
  (option) => option.value === detectedSdkLanguage.value,
)?.label || '')

const userPickedLanguageForProject = ref('')
watch(projectCode, () => {
  userPickedLanguageForProject.value = ''
})
watch(detectedSdkLanguage, (detected) => {
  if (!detected || userPickedLanguageForProject.value === projectCode.value) return
  if (sdkLanguage.value !== detected) {
    sdkLanguage.value = detected
  }
}, { immediate: true })
watch(sdkLanguage, () => {
  if (projectCode.value && detectedSdkLanguage.value && sdkLanguage.value !== detectedSdkLanguage.value) {
    userPickedLanguageForProject.value = projectCode.value
  }
})

const { csharpManifest, csharpLoading, pythonManifest, pythonLoading,
  nodeManifest, nodeLoading, goManifest, goLoading, phpManifest, phpLoading } =
  useSdkAccessWizardLanguage(sdkLanguage, project)
const selectedSdkManifest = computed(() => ({
  java: aiOnboardingManifest.value,
  csharp: csharpManifest.value,
  python: pythonManifest.value,
  node: nodeManifest.value,
  go: goManifest.value,
  php: phpManifest.value,
}[sdkLanguage.value] ?? null))
const selectedSdkLoading = computed(() => ({
  java: false,
  csharp: csharpLoading.value,
  python: pythonLoading.value,
  node: nodeLoading.value,
  go: goLoading.value,
  php: phpLoading.value,
}[sdkLanguage.value]))

watch([sdkLanguage, projectCode], resetManualChecks)
watch([gatewayBaseUrl, embedTokenPath], () => {
  manualChecks.gateway = false
  manualChecks.frontend = false
})

const sdkGuideUrl = computed(() => sdkGuideUrls[sdkLanguage.value])
const businessPageUrl = computed(() => normalizeBusinessPageUrl(project.value?.businessPageUrl))
const onboardingPackageUrl = computed(() => aiOnboardingManifest.value?.endpoints.skillPackageUrl)
const embedSdkInstallSnippet = computed(() => aiOnboardingManifest.value?.sdkArtifacts?.find(
  (artifact) => artifact.packageName === '@reachai/embed-chat',
)?.installCommandTemplate)

function goToResources() {
  if (!project.value || project.value.projectCode !== projectCode.value) return
  void router.push({
    name: 'ProjectBusinessResources',
    params: { projectCode: projectCode.value },
    query: { projectId: String(project.value.id) },
  })
}

function goToHttpApiResources() {
  const code = project.value?.projectCode || projectCode.value
  if (!code) return
  void router.push({
    name: 'ProjectBusinessResources',
    params: { projectCode: code },
    query: { tab: 'capabilities' },
  })
}

function goToRetrofitRecords() {
  const code = project.value?.projectCode || projectCode.value
  if (!code) return
  void router.push({
    name: 'ProjectRetrofitRecords',
    params: { projectCode: code },
  })
}

const registrySecretSetupSnippet = computed(
  () => aiOnboardingManifest.value?.security
    ?.secretSetupCommandTemplate || '',
)

const languageInstances = computed(() => {
  const language = effectiveSdkLanguage.value
  return language ? instances.value.filter(item => instanceMatchesSdkLanguage(item, language)) : []
})
const onlineInstanceCount = computed(() => languageInstances.value.filter((item) => item.status === 'ONLINE').length)
const {
  steps,
  activeStepIndex,
  completedStepCount,
  completedPercent,
  backendChecks,
  manualSdkCheck,
  canConfirmConnection,
  requiredStepCount,
} = useSdkAccessWizardProgress({
  activeStep,
  project,
  instances: languageInstances,
  checkResult,
  isSdkBackedProject,
  onlineInstanceCount,
  embedTokenPath,
  manualChecks,
})
const activeStepDetails = computed(() => steps.value[activeStepIndex.value] || steps.value[0])

const {
  starterApplicationSnippet,
  highlightedStarterApplicationSnippet,
  gatewaySnippet,
  highlightedGatewaySnippet,
  frontendSnippet,
  highlightedFrontendSnippet,
} = useSdkAccessWizardSnippets({
  projectCode,
  project,
  aiOnboardingManifest,
  gatewayBaseUrl,
  embedTokenPath,
})

const {
  application: csharpApplicationSnippet,
  startup: csharpStartupSnippet,
} = useSdkAccessWizardCsharpSnippets(project, csharpManifest)
const { startup: pythonStartupSnippet } = useSdkAccessWizardPythonSnippets(project, pythonManifest)
const { startup: nodeStartupSnippet } = useSdkAccessWizardNodeSnippets(project, nodeManifest)
const { startup: goStartupSnippet } = useSdkAccessWizardGoSnippets(project, goManifest)
const { startup: phpStartupSnippet, lifecycle: phpLifecycleSnippet } = useSdkAccessWizardPhpSnippets(project, phpManifest)

const {
  goPrev,
  goNext,
} = useSdkAccessWizardNavigation({
  activeStep,
  activeStepIndex,
  steps,
})

const { copyText } = useSdkAccessWizardActions()

const taskDrawerVisible = ref(false)
const taskActionBusy = ref(false)
const taskRecordMode = ref(false)
const taskRecordId = ref('')
const taskRecordLoadFailed = ref(false)
let taskRecordRequest = 0
const {
  selectedTaskDetail: taskRecordDetail,
  detailLoading: taskRecordLoading,
  refreshTask: refreshTaskRecord,
  reset: clearTaskRecord,
} = useAiCodingTask()
const taskDrawerTitle = computed(() => taskRecordMode.value ? '任务记录' : 'AI Coding 任务详情')
const taskDrawerLoading = computed(() => taskRecordMode.value ? taskRecordLoading.value : taskActionBusy.value)
const taskDrawerDetail = computed(() => {
  if (!taskRecordMode.value) return fullOnboardingTaskDetail.value
  if (taskRecordDetail.value?.task.taskId === taskRecordId.value) return taskRecordDetail.value
  return fullOnboardingTaskDetail.value?.task.taskId === taskRecordId.value
    ? fullOnboardingTaskDetail.value : null
})
const claimDialogVisible = ref(false)
const onboardingClaim = ref<AiCodingHandoffPackage | null>(null)
let claimScopeGeneration = 0

useSdkAccessWizardTaskRefresh({
  accessMode,
  projectCode,
  activeProjectCode: computed(() => project.value?.projectCode),
  paused: computed(() => loading.value || checking.value || taskLoading.value
    || taskDrawerVisible.value || claimDialogVisible.value || taskActionBusy.value),
  refresh: refreshOnboardingTaskInBackground,
})

async function runTaskAction<T>(
  action: () => Promise<T>,
  errorMessage: string,
): Promise<T | null> {
  taskActionBusy.value = true
  try {
    return await action()
  } catch (error) {
    ElMessage.error((error as Error).message || errorMessage)
    return null
  } finally {
    taskActionBusy.value = false
  }
}

async function openOnboardingTaskDetail() {
  taskDrawerVisible.value = true
  await runTaskAction(
    () => refreshOnboardingTask(),
    '加载任务详情失败',
  )
  await nextTick()
  focusTaskAction()
}

function openTaskRecords() {
  const taskId = onboardingTask.value?.taskId
  if (!taskId) return
  taskRecordMode.value = true
  taskRecordId.value = taskId
  taskDrawerVisible.value = true
  if (!taskDrawerDetail.value) void loadTaskRecord(taskId)
}

function selectTaskRecord(taskId: string) {
  if (taskDrawerLoading.value || !onboardingTasks.value.some(task => task.taskId === taskId)) return
  if (taskId === onboardingTask.value?.taskId && taskEntry.value === 'active') {
    clearRecordSelection()
    void openOnboardingTaskDetail()
    return
  }
  taskRecordMode.value = true
  void loadTaskRecord(taskId)
}

async function loadTaskRecord(taskId: string) {
  if (!taskRecordMode.value || !onboardingTasks.value.some((task) => task.taskId === taskId)) return
  const request = ++taskRecordRequest
  taskRecordId.value = taskId
  taskRecordLoadFailed.value = false
  try {
    await refreshTaskRecord(taskId)
  } catch {
    if (request === taskRecordRequest) taskRecordLoadFailed.value = true
  }
}

let pendingTaskAction: 'question' | 'acceptance' | 'verify' | null = null

function openTaskGuidance() {
  const action = taskGuidance.value.action
  pendingTaskAction = action === 'question' || action === 'acceptance' || action === 'verify' ? action : null
  void openOnboardingTaskDetail()
}

function focusTaskAction() {
  if (!pendingTaskAction || !taskDrawerVisible.value) return
  const drawer = document.querySelector<HTMLElement>('.ai-onboarding-task-drawer')
  const target = pendingTaskAction === 'question'
    ? drawer?.querySelector<HTMLElement>('.ai-task-questions textarea')
    : [...(drawer?.querySelectorAll<HTMLButtonElement>('.ai-task-detail > footer button') || [])]
      .find((button) => button.textContent?.includes(pendingTaskAction === 'acceptance' ? '确认验收通过' : '重新验证'))
  const section = pendingTaskAction === 'question'
    ? drawer?.querySelector<HTMLElement>('.ai-task-questions')
    : drawer?.querySelector<HTMLElement>('.ai-task-detail > footer')
  if (!target && !section) return
  ;(target || section)?.scrollIntoView({ block: 'center' })
  target?.focus({ preventScroll: true })
  pendingTaskAction = null
}

function clearRecordSelection() {
  pendingTaskAction = null
  taskRecordRequest += 1
  taskRecordMode.value = false
  taskRecordId.value = ''
  taskRecordLoadFailed.value = false
  clearTaskRecord()
}

watch(taskDrawerVisible, (visible) => {
  if (!visible) clearRecordSelection()
}, { flush: 'sync' })

watch(claimDialogVisible, (visible) => {
  if (!visible) onboardingClaim.value = null
})

async function handleOnboardingTaskRefresh() {
  if (taskRecordMode.value) {
    await loadTaskRecord(taskRecordId.value)
    return
  }
  await runTaskAction(
    () => refreshOnboardingTask(),
    '刷新任务详情失败',
  )
}

async function handleOnboardingTaskReissue(taskId: string) {
  const originProjectCode = projectCode.value
  const scopeGeneration = claimScopeGeneration
  onboardingClaim.value = null
  const response = await runTaskAction(() => issueAiCodingHandoff(taskId), '生成领取码失败')
  if (!response || scopeGeneration !== claimScopeGeneration || originProjectCode !== projectCode.value
      || currentOnboardingTaskDetail.value?.task.taskId !== taskId) return
  onboardingClaim.value = response.data
  taskDrawerVisible.value = false
  claimDialogVisible.value = true
}

async function handleOnboardingTaskAnswer(
  taskId: string,
  questionId: string,
  answer: string,
) {
  const result = await runTaskAction(
    () => answerOnboardingQuestion(taskId, questionId, answer),
    '回答写回失败',
  )
  if (result) ElMessage.success('回答已写回当前任务')
}

async function handleOnboardingTaskAcceptance(
  taskId: string,
  passed: boolean,
  message: string,
) {
  const result = await runTaskAction(
    () => finishOnboardingAcceptance(taskId, passed, message),
    '写入验收结果失败',
  )
  if (result) {
    ElMessage[passed ? 'success' : 'warning'](
      passed ? '任务验收已通过' : '任务已标记为验收不通过',
    )
  }
}

async function handleOnboardingTaskVerification(taskId: string) {
  const result = await runTaskAction(
    () => verifyOnboardingAcceptanceReadiness(taskId),
    '平台验证失败',
  )
  if (result) {
    ElMessage[result.acceptanceReady ? 'success' : 'warning'](
      result.acceptanceReady
        ? '平台验证已通过，现在可以验收'
        : `仍有 ${result.blockers.length} 项未通过平台验证`,
    )
  }
}

async function handleOnboardingTaskCancel(taskId: string) {
  const result = await runTaskAction(
    () => cancelOnboardingTask(taskId),
    '取消任务失败',
  )
  if (result) ElMessage.success('任务已取消')
}

const statusLabel = sdkAccessCheckStatusLabel
const accessStatusLabel = aiAccessStepStatusLabel

const hasActionableTask = computed(() => Boolean(onboardingTask.value
  && !aiCodingExecutionIsTerminal(onboardingTask.value.executionStatus)))
const taskEntry = computed(() => resolveSdkTaskEntry(onboardingTask.value?.executionStatus))

function openTaskEntry() {
  if (taskEntry.value === 'active') openTaskGuidance()
  else openTaskRecords()
}

const overview = computed(() => resolveSdkAccessOverview({
  loading: loading.value,
  sdkState: projectSdkAccessState.value,
  businessConnectionState: businessConnectionState.value,
  hasActionableTask: hasActionableTask.value,
  heartbeatReadFailed: instanceRefreshFailed.value,
  taskAction: taskGuidance.value.action,
  taskInterrupted: onboardingTask.value?.connection.status === 'TIMED_OUT'
    && taskGuidance.value.action === 'start' && taskGuidance.value.tone === 'warning',
  taskLoadFailed: Boolean(aiTaskLoadError.value) || taskRefreshFailed.value,
}))
const {
  connectedModules,
  availableModules,
  refreshModuleFacts,
} = useSdkAccessCapabilityModules({
  projectCode,
  project,
  isSdkBackedProject,
  instances,
  projectSdkAccessState,
  checkResult,
  taskDetail: currentOnboardingTaskDetail,
  aiDisplaySteps,
  aiReportAvailable,
  manualChecks,
})

async function handleRecheck() {
  await Promise.all([
    runCheck(),
    refreshModuleFacts(),
  ])
}

function openManualStepFromBoard(step: SdkAccessWizardStepKey) {
  activeStep.value = step
  accessMode.value = 'manual'
}

function handleCapabilityBoardNavigate(target: 'resources' | 'pages') {
  if (!project.value || project.value.projectCode !== projectCode.value) return
  void router.push({
    name: 'ProjectBusinessResources',
    params: { projectCode: projectCode.value },
    query: target === 'pages'
      ? { projectId: String(project.value.id), tab: 'pages' }
      : { projectId: String(project.value.id) },
  })
}

const showResourceAction = computed(() => accessMode.value === 'ai-coding' && !loading.value
  && projectSdkAccessState.value === 'connected' && !hasActionableTask.value)
const showOverviewActions = computed(() => (
  overview.value.action === 'check'
  || overview.value.action === 'start'
  || overview.value.action === 'resume'
  || overview.value.action === 'reload-task'
  || overview.value.action === 'task'
  || taskEntry.value !== 'hidden'
))

const taskActionLabel = computed(() => ({
  detail: '查看进度',
  question: '查看并回答',
  acceptance: '查看并验收',
  verify: '查看验证',
  none: '',
  start: '',
}[taskGuidance.value.action]))

const overviewEyebrow = computed(() => {
  if (loading.value) return '正在检查接入状态'
  if (businessConnectionState.value === 'connected') return '已收到实例心跳'
  if (businessConnectionState.value === 'unknown') return '连接状态待确认'
  return instances.value.length ? '业务系统当前离线' : '等待业务系统接入'
})

watch([projectCode, platformSessionId], () => {
  claimScopeGeneration += 1
  resetManualChecks()
  onboardingClaim.value = null
  claimDialogVisible.value = false
  taskDrawerVisible.value = false
  if (platformSessionId.value) void loadAll()
}, { flush: 'sync' })
onMounted(loadAll)
</script>

<style scoped lang="scss">
@use './styles/SdkAccessWizard.scss';
@use './styles/SdkTaskOverview';
@use './styles/SdkAccessWizard.ai-coding.figma.scss' as aiCodingFigma;
</style>
