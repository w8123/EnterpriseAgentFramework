<template>
  <div class="sdk-access-page project-workbench-page workbench-page--list" :class="[theme === 'dark' ? 'is-dark-skin' : 'is-light-skin', { 'sdk-access-page--ai': accessMode === 'ai-coding' }]">
    <span class="page-ambient-center" aria-hidden="true" />
    <PageHeader
      variant="workbench"
      domain="project"
      presentation="plain"
      title="项目接入工作台"
      :description="accessMode === 'manual' ? '接入业务系统，核对 SDK 同步、业务身份和页面对话。' : undefined"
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
            appearance="filled"
            aria-label="SDK 接入方式"
          />
        </div>
      </template>
    </PageHeader>

    <LiquidGlassNotice
      v-if="project && !isSdkBackedProject"
      class="page-alert"
      type="warning"
      title="当前项目不是 SDK 接入项目"
      description="项目接入工作台仅适用于 SDK 接入或混合接入项目；OpenAPI 导入项目请继续使用「业务能力」页面管理 HTTP API 与重新扫描文档。"
    />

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
      <SdkAgentReadinessPanel v-if="project && project.projectCode === projectCode && projectCode"
        :project-id="project.id" :project-code="projectCode" :hide-when-empty="true"
        :show-resource-grants-action="true" :refresh-trigger="sdkReadinessRefresh"
        @open-resource-grants="openResourceGrants" />
      <section v-show="accessMode === 'manual'" class="manual-access-pane wizard-shell">
        <section class="step-progress access-progress--refined" aria-label="SDK 接入步骤">
          <div class="access-progress">
            <span>
              接入清单
              <strong>{{ completedStepCount }}/{{ steps.length }}</strong>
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
            <span class="step-index">
              <el-icon v-if="step.done"><Check /></el-icon>
              <span v-else class="step-dot" />
            </span>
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
              <h3>注册能力与身份桥</h3>
              <p>替换示例类型并实现从已登录业务会话解析员工，以及将受验证身份带入业务授权的适配器。业务系统继续执行数据权限与事务校验。</p>
              <CodeSnippetBlock variant="guide" title="Program.cs" :code="csharpStartupSnippet" @copy="copyText" />
            </section>
            </template>
            <template v-else-if="sdkLanguage === 'go'">
            <section class="config-section">
              <h3>配置业务服务和身份桥</h3>
              <p>项目凭据由后端安全保存，业务身份从可信登录态还原；业务系统继续校验角色、租户和数据权限。具体 API 和示例见源码包内 README。</p>
              <p>以下是初始化片段，请接入已有业务服务：监听后调用 sdk.Start(ctx)，退出时调用 sdk.Stop(ctx)，并实现身份桥与业务处理函数。</p>
              <CodeSnippetBlock variant="guide" title="Go net/http 接入示例" :code="goStartupSnippet" @copy="copyText" />
            </section>
            </template>
            <template v-else-if="sdkLanguage === 'python'">
            <section class="config-section">
              <h3>配置业务服务和身份桥</h3>
              <p>将业务登录态与项目凭据交由服务端处理；注册能力时保留业务系统自己的权限、租户与事务校验。不要将项目密钥放入浏览器或代码仓库。</p>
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
            <el-checkbox v-model="manualChecks.starter">我已完成 SDK 引入与配置</el-checkbox>
            </template>

            <template v-else-if="activeStep === 'capabilities'">
            <section class="config-section">
              <h3>从一个只读方法开始</h3>
              <template v-if="sdkLanguage === 'java'">
                <p>在业务 Spring Bean 的公开方法上加 <code>@ReachCapability</code>，使用唯一且稳定的名称，用 <code>@ReachParam</code> 描述参数。<code>@ReachOutput</code> 可用于说明返回 DTO 字段。</p>
                <CodeSnippetBlock variant="guide" title="Java · 在已有业务方法上声明能力" :code="javaCapabilitySnippet" @copy="copyText" />
                <p>将示例注解加到已有的、执行授权检查的真实业务方法上。使用 <code>ANNOTATED_ONLY</code> 并按需设置 <code>scan-packages</code> 限定业务包。</p>
              </template>
              <p v-else>沿用上一步的 SDK 初始化代码。C# 用 Attribute，Python 用装饰器，Node.js 和 Go 用 SDK 注册方法。用实际业务处理器替换示例，声明准确的入参、出参和副作用。</p>
              <p>依赖当前用户的方法应声明业务身份必需。写方法要声明真实副作用，后续按项目的审批策略验收。仅接入页面对话时，按原有能力范围核对。</p>
              <el-link :href="sdkLanguage === 'java' ? integrationGuideUrl + '#java-系统' : sdkGuideUrl" type="primary" target="_blank" rel="noopener noreferrer">查看当前技术栈的业务方法示例</el-link>
            </section>
            <section v-if="sdkLanguage === 'java'" class="config-section">
              <h3>在业务代码中调用平台资源与工作流（混合模式）</h3>
              <p>Starter 会自动装配统一入口 <code>ReachAiClient</code>：业务方法继续写在代码里，复杂编排可在 Workflow Studio 完成，业务 Service 注入 <code>ReachAiClient</code> 即可按别名调用模型/知识库或触发已发布工作流（需先在项目详情的「项目资源授权」配置别名）。</p>
              <CodeSnippetBlock variant="guide" title="Java · 注入 ReachAiClient 统一调用" :code="javaUnifiedClientSnippet" @copy="copyText" />
            </section>
            <el-checkbox v-model="manualChecks.capabilities">我已核对本次开放范围并完成所需的能力声明</el-checkbox>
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
              <p>使用注入了注册凭据的业务环境启动服务。点击下方「刷新平台自检」，在当前语言下看到在线实例后，继续同步。</p>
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
              <h3>2. 同步并核对能力</h3>
              <p v-if="sdkLanguage === 'java'">Java 注解模式默认在项目注册后同步业务方法。可在「代码 Agent 接入」核对节点依赖。需要验证平台到业务系统的签名回调时，执行下方扫描。</p>
              <p>打开本项目的「业务能力」页面，点击顶栏「同步 SDK」扫描并同步接口，在能力目录核对本次开放的方法及输入输出，并通过顶栏「待确认变更」显式接纳需要生效的契约变化。</p>
              <el-link v-if="capabilitySyncHref" :href="capabilitySyncHref" type="primary" target="_blank" rel="noopener noreferrer">打开业务能力</el-link>
            </section>
            <section class="config-section">
              <h3>3. 查看平台证据</h3>
              <p>自检读取项目的注册凭据、心跳与签名回调证据。项目存在多种 SDK 时，请在同步结果里核对实际实例和能力。</p>
              <LiquidGlassButton type="primary" :loading="checking" @click="runCheck">刷新平台自检</LiquidGlassButton>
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
            <p v-if="!canConfirmSync && !manualChecks.sync">项目自检通过且所选语言实例在线后，可确认本次同步。</p>
            <el-checkbox v-model="manualChecks.sync" :disabled="!canConfirmSync && !manualChecks.sync">我已核对本次同步的能力和契约变化</el-checkbox>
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
              <p>在宿主页面添加 <code>&lt;div id="reachai-chat"&gt;&lt;/div&gt;</code>，填写实际页面标识和名称。登录后测试收发消息，退出时确认对话已销毁。业务系统使用自定义 Broker 时，按实际路径、认证和请求格式适配。</p>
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
              <el-link :href="embedGuideUrl" type="primary" target="_blank" rel="noopener noreferrer">查看挂载示例、页面动作与配置说明</el-link>
              <p v-if="businessPageUrl"><el-link :href="businessPageUrl" type="primary" target="_blank" rel="noopener noreferrer">打开业务系统</el-link></p>
            </section>
            <el-checkbox v-model="manualChecks.frontend">我已在登录后的业务页面挂载对话</el-checkbox>
            </template>
            </div>
        </section>

        <footer class="wizard-footer">
          <span class="footer-actions">
            <el-button :disabled="activeStepIndex === 0" @click="goPrev">上一步</el-button>
            <el-button type="primary" :disabled="activeStepIndex === steps.length - 1" @click="goNext">下一步</el-button>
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
            <h2>{{ overview.title }}</h2>
            <p v-if="overview.description">{{ overview.description }}</p>
          </div>
          <SdkBusinessConnectionIllustration
            class="ai-task-overview__illustration"
            :state="businessConnectionState"
            :status-label="businessHeartbeatLabel"
          />
          <div v-if="showOverviewActions" class="ai-task-overview__actions">
            <LiquidGlassButton
              v-if="overview.action === 'check'"
              source="backdrop"
              type="primary"
              :icon="Refresh"
              :loading="checking"
              :disabled="!project"
              @click="runCheck"
            >重新检查</LiquidGlassButton>
            <LiquidGlassButton
              v-else-if="overview.action === 'reload-task'"
              type="primary"
              :loading="taskLoading"
              @click="retryOnboardingTaskLoad"
            >重新加载任务</LiquidGlassButton>
            <AiHandoffButton
              v-else-if="showHandoffAction && !showConnectionSteps"
              scenario="project-workbench-onboarding"
              :context="{ projectCode: project?.projectCode || projectCode }"
              :label="overview.action === 'resume' ? '继续接入' : '开始接入'"
              source="backdrop"
              type="primary"
            />
            <LiquidGlassButton
              v-else-if="overview.action === 'task'"
              source="backdrop"
              type="primary"
              @click="openTaskGuidance"
            >{{ taskActionLabel }}</LiquidGlassButton>
            <LiquidGlassButton
              v-if="panels.task === 'record'"
              link
              :icon="Document"
              aria-haspopup="dialog"
              @click="openTaskRecords"
            >任务记录</LiquidGlassButton>
          </div>
        </section>

        <LiquidGlassCard v-if="showConnectionSteps" class="ai-connection-steps-panel" source="backdrop">
          <AiHandoffPanel
            :active="accessMode === 'ai-coding' && showConnectionSteps"
            scenario="project-workbench-onboarding"
            :context="{ projectCode: project?.projectCode || projectCode }"
          >
            <template #task="{ copyButtonType, copy, copying, copied, copyError, previewOpen, togglePreview, previewId, taskPrompt, missing }">
              <header class="ai-connect-steps-header">
                <h2 id="ai-connect-steps-title">{{ overview.action === 'resume' ? '继续完成接入' : '怎么接入' }}</h2>
                <p>{{ overview.action === 'resume' ? '复制最新任务说明发回原对话，服务启动后回来一键核验。' : '三步交给你的 AI 编程工具完成接入，完成后回来一键核验。' }}</p>
              </header>
              <ol class="ai-connect-steps" aria-labelledby="ai-connect-steps-title" role="list">
                <li class="ai-connect-step-card" :class="{ 'is-done': copied, 'is-active': !copied }">
                  <div class="ai-connect-step-top">
                    <span class="ai-connect-step-num" aria-hidden="true">01</span>
                    <span class="ai-connect-step-tag" :class="{ 'is-done': copied }">
                      {{ copied ? '已复制' : '准备任务' }}
                    </span>
                  </div>
                  <div class="ai-connect-step-body">
                    <strong>复制说明</strong>
                    <p>包含项目标识、接入指引与平台验收清单。</p>
                  </div>
                  <div class="ai-connect-step-footer">
                    <LiquidGlassButton
                      :type="copied ? 'default' : copyButtonType"
                      size="small"
                      source="backdrop"
                      :disabled="!!missing.length || copying"
                      :icon="copied ? Select : CopyDocument"
                      :aria-busy="copying"
                      data-testid="sdk-inline-copy-prompt"
                      @click="copy"
                    >{{ copied ? '已复制' : '复制任务说明' }}</LiquidGlassButton>
                    <LiquidGlassButton
                      v-if="!missing.length"
                      link
                      size="small"
                      source="backdrop"
                      :aria-expanded="previewOpen"
                      :aria-controls="previewId"
                      @click="togglePreview"
                    >{{ previewOpen ? '收起说明' : '查看说明' }}</LiquidGlassButton>
                  </div>
                </li>
                <li class="ai-connect-step-card" :class="{ 'is-active': copied }">
                  <div class="ai-connect-step-top">
                    <span class="ai-connect-step-num" aria-hidden="true">02</span>
                    <span class="ai-connect-step-tag" :class="{ 'is-active': copied }">
                      {{ copied ? '下一步' : '交给工具' }}
                    </span>
                  </div>
                  <div class="ai-connect-step-body">
                    <strong>{{ overview.action === 'resume' ? '发回原对话' : '发给 AI' }}</strong>
                    <p>{{ overview.action === 'resume' ? '粘贴到上次用的 AI 对话，继续完成改动与启动。' : '在 AI 工具中打开系统代码并粘贴任务。' }}</p>
                  </div>
                  <div class="ai-connect-step-footer ai-connect-step-footer--tools">
                    <div class="ai-connect-tool-row" aria-label="支持 Cursor、Claude Code、Codex、TRAE 等 AI Coding 工具">
                      <span
                        v-for="tool in supportedAiTools"
                        :key="tool.key"
                        class="ai-connect-tool-badge"
                        :title="tool.label"
                      >
                        <span
                          v-if="tool.mask && tool.icon"
                          class="ai-connect-tool-badge__mask"
                          :style="{ maskImage: `url(${JSON.stringify(tool.icon)})` }"
                          aria-hidden="true"
                        />
                        <img v-else-if="tool.icon" :src="tool.icon" alt="" width="16" height="16" aria-hidden="true" />
                      </span>
                    </div>
                    <span class="ai-connect-tool-caption">支持主流 AI Coding 工具</span>
                  </div>
                </li>
                <li class="ai-connect-step-card">
                  <div class="ai-connect-step-top">
                    <span class="ai-connect-step-num" aria-hidden="true">03</span>
                    <span class="ai-connect-step-tag">平台验收</span>
                  </div>
                  <div class="ai-connect-step-body">
                    <strong>回来检查</strong>
                    <p>业务服务启动后，回来触发实例心跳与签名核验。</p>
                  </div>
                  <div class="ai-connect-step-footer">
                    <LiquidGlassButton
                      :type="copied ? 'primary' : 'default'"
                      size="small"
                      source="backdrop"
                      :icon="Refresh"
                      :loading="checking"
                      :disabled="!project"
                      data-testid="sdk-inline-recheck"
                      @click="runCheck"
                    >重新检查</LiquidGlassButton>
                  </div>
                </li>
              </ol>
              <div v-if="previewOpen && !missing.length" class="ai-connect-steps-preview">
                <div class="ai-connect-steps-preview__bar">
                  <span>任务说明预览</span>
                  <LiquidGlassButton
                    link
                    size="small"
                    source="backdrop"
                    @click="togglePreview"
                  >收起</LiquidGlassButton>
                </div>
                <pre
                  :id="previewId"
                  class="ai-connect-steps-prompt"
                  tabindex="0"
                  aria-label="完整任务说明"
                >{{ taskPrompt }}</pre>
              </div>
              <p v-if="copied" class="ai-connect-steps-feedback" role="status">
                <el-icon aria-hidden="true"><Select /></el-icon>
                <span>已复制任务说明，粘贴给你的 AI 工具即可。</span>
              </p>
              <p v-if="copyError" class="ai-connect-steps-error" role="alert">{{ copyError }}</p>
            </template>
          </AiHandoffPanel>
        </LiquidGlassCard>

        <LiquidGlassNotice
          v-if="(aiTaskLoadError || taskRefreshFailed) && overview.action !== 'reload-task'"
          type="warning"
          :title="taskRefreshFailed ? '任务状态刷新失败，当前显示上次成功的数据。' : '暂时读不到 AI Coding 任务。'"
        >
          <template #actions>
            <LiquidGlassButton link :loading="taskLoading" @click="retryOnboardingTaskLoad">重试</LiquidGlassButton>
          </template>
        </LiquidGlassNotice>

        <OnboardingModuleClosedLoopPanel
          v-if="project?.projectCode || projectCode"
          :project-code="project?.projectCode || projectCode"
          :project-online="projectOnlineInstanceCount > 0"
          :can-write="canWriteProject"
          :active="accessMode === 'ai-coding'"
          :initial-expand-module="initialExpandModule"
          @opened="loadAll"
          @stage-change="closedLoopStage = $event"
        />

        <div v-if="showDiagnosticPanels" class="ai-diagnostic-panels" :class="{
          'ai-diagnostic-panels--with-task': panels.task === 'expanded',
          'ai-diagnostic-panels--without-heartbeat': panels.heartbeat === 'hidden',
          'ai-diagnostic-panels--with-history': showOfflineHistory,
        }">
          <LiquidGlassCard class="ai-workbench-panel ai-platform-checks" source="backdrop" aria-label="平台接入检查">
            <header class="ai-panel-header ai-platform-checks__header">
              <h2>平台接入检查</h2>
              <LiquidGlassButton v-if="overview.action !== 'check'" link :icon="Refresh" :loading="checking" :disabled="!project" @click="runCheck">
                重新检查
              </LiquidGlassButton>
            </header>
            <template v-if="platformCheckItems.length">
              <ul class="ai-check-list" role="list" aria-label="平台检查结果" aria-live="polite" :aria-busy="checking">
                <li v-for="item in platformCheckItems" :key="item.key">
                  <span>{{ platformCheckLabels[item.key] || item.label }}</span>
                  <span class="ai-check-status" :data-status="item.status">{{ statusLabel(item.status) }}</span>
                </li>
              </ul>
              <p v-if="!hasConversationCheck" class="ai-workbench-note">需要在业务页面嵌入助手时，请另行验证登录后对话。</p>
              <p v-if="platformVerificationPending" class="ai-workbench-note" role="status">整体验证仍待确认。</p>
              <LiquidGlassButton
                class="ai-platform-checks__more"
                link
                aria-haspopup="dialog"
                @click="checkDetailsVisible = true"
              >排查详情</LiquidGlassButton>
            </template>
            <p v-else class="ai-workbench-note" role="status">
              {{ loading ? '正在读取检查结果…' : '点「重新检查」读取平台检查。' }}
            </p>
          </LiquidGlassCard>

          <LiquidGlassCard v-if="panels.task === 'expanded' && onboardingTask" class="ai-workbench-panel ai-task-summary-panel" source="backdrop" aria-label="AI Coding 任务">
            <header class="ai-panel-header">
              <h2>AI Coding 任务</h2>
              <LiquidGlassButton class="ai-task-summary-panel__details" link aria-haspopup="dialog" @click="openOnboardingTaskDetail">
                任务详情 <el-icon aria-hidden="true"><ArrowRight /></el-icon>
              </LiquidGlassButton>
            </header>
            <div class="ai-task-summary-panel__identity">
              <span class="ai-task-summary-panel__tool-icon" aria-hidden="true">
                <span
                  v-if="onboardingTask.executorProvider === 'CURSOR' && taskProviderIcon"
                  class="ai-task-summary-panel__tool-mask"
                  :style="{ maskImage: `url(${JSON.stringify(taskProviderIcon)})` }"
                />
                <img v-else-if="taskProviderIcon" :src="taskProviderIcon" alt="" width="26" height="26" />
                <el-icon v-else :size="24"><Monitor /></el-icon>
              </span>
              <div class="ai-task-summary-panel__identity-copy">
                <h3>{{ onboardingTask.title }}</h3>
                <p>{{ aiCodingProviderLabel(onboardingTask.executorProvider) }}</p>
              </div>
              <el-tag :type="aiCodingTaskStatusTagType(onboardingTask)" effect="light" size="small" round>
                {{ aiCodingTaskStatusLabel(onboardingTask) }}
              </el-tag>
            </div>
            <AiCodingTaskMetadata :task="onboardingTask" compact />
            <ul v-if="aiReportAvailable" class="ai-progress-steps" role="list" aria-label="AI 接入结果">
              <li v-for="item in aiDisplaySteps" :key="item.stepKey" class="ai-progress-step">
                <div class="ai-progress-step__header">
                  <strong>{{ item.title }}</strong>
                  <span class="ai-check-status" :data-status="item.status">{{ accessStatusLabel(item.status) }}</span>
                </div>
                <p v-if="item.message" class="ai-workbench-note">{{ item.message }}</p>
              </li>
            </ul>
            <p v-else class="ai-workbench-note ai-task-summary-panel__result">
              <el-icon aria-hidden="true"><Document /></el-icon>
              <span>{{ taskResultText }}</span>
            </p>
            <LiquidGlassButton
              v-if="taskNeedsFollowUp && overview.action !== 'task'"
              class="ai-task-summary-panel__follow-up"
              link
              aria-haspopup="dialog"
              @click="openTaskGuidance"
            >{{ taskActionLabel }}</LiquidGlassButton>
          </LiquidGlassCard>

          <LiquidGlassCard v-if="panels.task === 'expanded'" class="ai-workbench-panel ai-task-activity-panel" source="backdrop" aria-label="任务动态">
            <header class="ai-panel-header">
              <h2>任务动态</h2>
              <LiquidGlassButton v-if="hiddenTaskEventCount" link aria-haspopup="dialog" @click="openTaskEvents">
                查看全部 {{ taskEvents.length }} 条
              </LiquidGlassButton>
            </header>
            <AiCodingTaskTimeline v-if="recentTaskEvents.length" :events="recentTaskEvents" compact>
              <template v-if="hiddenTaskEventCount" #continuation>
                <LiquidGlassButton
                  class="ai-task-activity-panel__more"
                  size="small"
                  link
                  :aria-label="`还有 ${hiddenTaskEventCount} 条任务动态，查看全部`"
                  aria-haspopup="dialog"
                  @click="openTaskEvents"
                >
                  <el-icon aria-hidden="true"><MoreFilled /></el-icon>
                  <span>还有 {{ hiddenTaskEventCount }} 条</span>
                </LiquidGlassButton>
              </template>
            </AiCodingTaskTimeline>
            <p v-else class="ai-workbench-note" role="status">{{ emptyTaskActivityText }}</p>
          </LiquidGlassCard>

          <LiquidGlassCard v-if="panels.heartbeat !== 'hidden'" class="ai-workbench-panel ai-heartbeat-panel" :data-state="heartbeatPanelVisualState" source="backdrop" aria-label="业务服务心跳">
            <header class="ai-panel-header">
              <h2>
                <svg class="ai-heartbeat-panel__icon" viewBox="0 0 20 20" fill="none" aria-hidden="true">
                  <path d="M1.5 10h4l2.4-6 3.7 12 2.4-6h4.5" stroke="currentColor"
                    stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" />
                </svg>
                业务服务心跳
              </h2>
              <span class="ai-heartbeat-panel__state" :data-state="heartbeatPanelVisualState" role="status">
                {{ businessHeartbeatLabel }}
              </span>
            </header>
            <p v-if="panels.heartbeat === 'unavailable'" class="ai-workbench-note" role="status">
              暂时查不到业务服务的在线状态，点「重新检查」重试。
            </p>
            <SdkBusinessHeartbeatSignal
              v-else
              :key="projectCode"
              :state="businessConnectionState"
              :recorded-at="latestHeartbeatRecord"
              :observed-at="loading ? null : instancesObservedAt"
              :active="accessMode === 'ai-coding'"
            />
            <dl class="ai-workbench-facts">
              <div>
                <dt>在线实例数</dt>
                <dd>{{ panels.heartbeat === 'unavailable' ? '—' : projectOnlineInstanceCount }}</dd>
              </div>
              <div v-if="panels.heartbeat === 'unavailable' && instancesObservedAt !== null">
                <dt>上次成功读取</dt>
                <dd><time :datetime="new Date(instancesObservedAt).toISOString()">{{ formatDateTime(instancesObservedAt) }}</time></dd>
              </div>
              <div>
                <dt>{{ heartbeatRecordLabel }}</dt>
                <dd>
                  <time v-if="latestHeartbeatRecord" :datetime="latestHeartbeatRecord">{{ formatDateTime(latestHeartbeatRecord) }}</time>
                  <span v-else>暂无记录</span>
                </dd>
              </div>
            </dl>
          </LiquidGlassCard>

          <template v-if="showOfflineHistory && latestInstanceRecord">
            <LiquidGlassCard class="ai-workbench-panel ai-access-info-panel" source="backdrop" aria-label="接入信息">
              <header class="ai-panel-header"><h2>接入信息</h2></header>
              <dl class="ai-workbench-facts">
                <div>
                  <dt>实例 ID</dt>
                  <dd>{{ latestInstanceRecord.instanceId }}</dd>
                </div>
                <div v-if="latestInstanceRecord.sdkVersion">
                  <dt>SDK 版本</dt>
                  <dd>{{ latestInstanceRecord.sdkVersion }}</dd>
                </div>
                <div v-if="latestInstanceRecord.appVersion">
                  <dt>应用版本</dt>
                  <dd>{{ latestInstanceRecord.appVersion }}</dd>
                </div>
                <div v-if="onboardingTask">
                  <dt>AI 接入任务</dt>
                  <dd>{{ onboardingTask.title }} · {{ aiCodingProviderLabel(onboardingTask.executorProvider) }}</dd>
                </div>
              </dl>
            </LiquidGlassCard>

            <LiquidGlassCard class="ai-workbench-panel ai-recent-history-panel" source="backdrop" aria-label="最近动态">
              <header class="ai-panel-header"><h2>最近动态</h2></header>
              <AiCodingTaskTimeline v-if="offlineActivity.length" :events="offlineActivity" compact />
              <p v-else class="ai-workbench-note">暂无可展示的接入动态。</p>
            </LiquidGlassCard>
          </template>

        </div>
      </section>
    </main>

    <AppDrawer v-model="checkDetailsVisible" title="接入排查详情" size="min(640px, 100%)">
      <div class="ai-platform-checks__details">
        <section v-if="selfCheckReadiness.length">
          <h3>{{ selfCheckSource === 'TASK' ? '当前接入任务的检查' : '最近一次检查结果' }}</h3>
          <ul class="ai-evidence-list" role="list">
            <li v-for="item in selfCheckReadiness" :key="item.key">
              <div><strong>{{ item.label }}</strong><span class="ai-check-status" :data-status="item.status">{{ statusLabel(item.status) }}</span></div>
              <p>{{ item.message }}</p>
              <small>{{ readinessSource(item) }}</small>
            </li>
          </ul>
        </section>
        <section v-if="checkResult?.checks?.length">
          <h3>手动检查明细</h3>
          <ul class="ai-evidence-list" role="list">
            <li v-for="item in checkResult.checks" :key="item.key">
              <div><strong>{{ item.label }}</strong><span class="ai-check-status" :data-status="item.status">{{ statusLabel(item.status) }}</span></div>
              <p>{{ item.message }}</p>
              <small v-if="item.evidence">{{ item.evidence }}</small>
            </li>
          </ul>
        </section>
      </div>
    </AppDrawer>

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
        v-if="taskRecordMode && onboardingTasks.length > 1"
        class="ai-task-record-selector"
        :model-value="taskRecordId"
        :disabled="taskRecordLoading"
        aria-label="选择接入任务记录"
        @update:model-value="loadTaskRecord"
      >
        <el-option
          v-for="task in onboardingTasks"
          :key="task.taskId"
          :value="task.taskId"
          :label="`${task.title} · ${formatDateTime(task.createdAt)}`"
        />
      </LiquidGlassSelect>
      <LiquidGlassNotice v-if="taskRecordMode && taskRecordLoadFailed" type="warning" title="暂时读不到任务记录，可以点「刷新」重试。" />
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
    <AiHandoffDialog v-model="claimDialogVisible" scenario="ai-coding-task"
      :context="{ taskId: onboardingClaim?.taskId, claimCode: onboardingClaim?.activationCode }" />
    <ProjectResourceGrantsDrawer
      v-model="resourceGrantsDrawerVisible"
      :project-id="project?.id || null"
      :project-code="project?.projectCode || projectCode"
      :can-write="canWriteProject"
      :initial-model-alias="resourceGrantsModelAlias"
      :initial-executor-alias="resourceGrantsExecutorAlias"
      @saved="sdkReadinessRefresh++"
    />
  </div>
</template>

<script setup lang="ts">
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import AiHandoffDialog from '@/components/ai-access/AiHandoffDialog.vue'
import AiHandoffPanel from '@/components/ai-access/AiHandoffPanel.vue'
import { issueAiCodingHandoff } from '@/api/aiCodingTasks'
import type { AiCodingHandoffPackage } from '@/types/aiCodingTask'
import AppDrawer from '@/components/common/AppDrawer.vue'
import AiCodingTaskDetailPanel from '@/components/ai-coding/AiCodingTaskDetailPanel.vue'
import AiCodingTaskMetadata from '@/components/ai-coding/AiCodingTaskMetadata.vue'
import AiCodingTaskTimeline from '@/components/ai-coding/AiCodingTaskTimeline.vue'
import { aiCodingProviderIcons } from '@/components/ai-coding/aiCodingProviderIcons'
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  ArrowRight,
  Check,
  CopyDocument,
  Document,
  Download,
  Monitor,
  MoreFilled,
  Refresh,
  Select,
} from '@element-plus/icons-vue'
import { useTheme } from '@/composables/useTheme'
import { useAiCodingTask } from '@/composables/useAiCodingTask'
import { aiCodingExecutionIsTerminal, aiCodingProviderLabel, aiCodingTaskStatusLabel, aiCodingTaskStatusTagType } from '@/utils/aiCodingPresentation'
import { normalizeBusinessPageUrl } from '@/utils/businessPageUrl'
import { formatDateTime } from '@/utils/dateTime'
import CodeSnippetBlock from '@/components/common/CodeSnippetBlock.vue'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassNotice, LiquidGlassSelect } from '@/components/common/liquid-glass'
import HeaderModeSwitch, { type HeaderModeOption } from '@/components/common/HeaderModeSwitch.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import ProjectRouteMissingState from '@/views/registry/components/ProjectRouteMissingState.vue'
import SdkAgentReadinessPanel from '@/views/registry/components/SdkAgentReadinessPanel.vue'
import ProjectResourceGrantsDrawer from '@/views/registry/components/ProjectResourceGrantsDrawer.vue'
import ProjectWorkbenchLoadErrorState from '@/views/registry/components/ProjectWorkbenchLoadErrorState.vue'
import { platformSessionUser } from '@/auth/platformSession'
import { hasPlatformResourcePermission, PLATFORM_PERMISSION_WRITE } from '@/auth/platformAccess'
import SdkArtifactInstall from '@/views/registry/components/SdkArtifactInstall.vue'
import SdkBusinessConnectionIllustration from '@/views/registry/components/SdkBusinessConnectionIllustration.vue'
import SdkBusinessHeartbeatSignal from '@/views/registry/components/SdkBusinessHeartbeatSignal.vue'
import OnboardingModuleClosedLoopPanel from '@/views/registry/components/OnboardingModuleClosedLoopPanel.vue'
import type { OnboardingCheckpointStage } from '@/api/projectOnboardingCheckpoint'
import { projectCapabilityWorkspaceLocation } from '@/views/capability/businessCapabilityRoutes'
import { useSdkAccessWizardActions } from '@/views/registry/composables/useSdkAccessWizardActions'
import { useSdkAccessWizardData } from '@/views/registry/composables/useSdkAccessWizardData'
import { useSdkAccessWizardTaskRefresh } from '@/views/registry/composables/useSdkAccessWizardTaskRefresh'
import { useSdkAccessWizardNavigation } from '@/views/registry/composables/useSdkAccessWizardNavigation'
import { instanceMatchesSdkLanguage, useSdkAccessWizardProgress } from '@/views/registry/composables/useSdkAccessWizardProgress'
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
  buildOfflineSdkActivity,
  embedGuideUrl,
  integrationGuideUrl,
  isClosedLoopInProgress,
  resolveSdkAccessOverview,
  resolveSdkAccessWorkbenchPanels,
  sdkAccessCheckStatusLabel,
  sdkGuideUrls,
  shouldShowSdkDiagnosticPanels,
} from '@/views/registry/sdkAccessWizardViewModel'
const { theme } = useTheme()
const route = useRoute()
const router = useRouter()
const initialExpandModule = computed(() => {
  const raw = Array.isArray(route.query.expandModule) ? route.query.expandModule[0] : route.query.expandModule
  return typeof raw === 'string' && raw.trim() ? raw.trim() : ''
})
const javaCapabilitySnippet = `@ReachCapability(
    name = "order.query", title = "查询订单",
    description = "查询当前用户有权查看的订单",
    sideEffect = ReachSideEffectLevel.READ,
    businessIdentityRequired = true)
public OrderView query(@ReachParam(name = "orderId", required = true) String orderId) {
    return orderService.findVisibleOrder(orderId);
}`

const javaUnifiedClientSnippet = `@Autowired
private ReachAiClient reachAi;

// 1. 按项目授权别名调用大模型与本地知识库（密钥保存在平台）
String summary = reachAi.generate("order-summary", "归纳订单事实：" + orderSummary);
List<ReachAiResources.Evidence> docs = reachAi.searchKnowledge("return-policy", question, 5);

// 2. 触发本项目在 Studio 或代码中已发布的 Workflow
ReachWorkflowClient.WorkflowExecutionResult res = reachAi.runWorkflow(
    "order-refund-check",
    Collections.singletonMap("orderId", orderId));`

const resourceGrantsDrawerVisible = ref(false)
const resourceGrantsModelAlias = ref('')
const resourceGrantsExecutorAlias = ref('')
const sdkReadinessRefresh = ref(0)

function openResourceGrants(payload?: { modelAlias?: string; executorAlias?: string }) {
  resourceGrantsModelAlias.value = payload?.modelAlias || ''
  resourceGrantsExecutorAlias.value = payload?.executorAlias || ''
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
  detectedSdkLanguage,
  effectiveSdkLanguage,
  selfCheckReadiness,
  selfCheckSource,
  selfCheckVerified,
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
  onlineInstanceCount: projectOnlineInstanceCount,
  instancesObservedAt,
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
  sdkLanguage,
  accessMode,
})

const canWriteProject = computed(() => hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants, PLATFORM_PERMISSION_WRITE, 'PROJECT', null, projectCode.value,
))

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
const capabilitySyncHref = computed(() => project.value?.id && isSdkBackedProject.value
  ? router.resolve(projectCapabilityWorkspaceLocation(project.value)).href
  : '')

const registrySecretSetupSnippet = computed(
  () => aiOnboardingManifest.value?.security
    ?.secretSetupCommandTemplate || '',
)

const languageInstances = computed(() => instances.value.filter((item) => instanceMatchesSdkLanguage(item, effectiveSdkLanguage.value)))
const onlineInstanceCount = computed(() => languageInstances.value.filter((item) => item.status === 'ONLINE').length)
const {
  steps,
  activeStepIndex,
  completedStepCount,
  completedPercent,
  backendChecks,
  manualSdkCheck,
  canConfirmSync,
} = useSdkAccessWizardProgress({
  activeStep,
  project,
  instances: languageInstances,
  onboardingTask,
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
  projectCode,
})

const { copyText } = useSdkAccessWizardActions()

const taskDrawerVisible = ref(false)
const checkDetailsVisible = ref(false)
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
  if (!taskRecordMode.value) return currentOnboardingTaskDetail.value
  if (taskRecordDetail.value?.task.taskId === taskRecordId.value) return taskRecordDetail.value
  return currentOnboardingTaskDetail.value?.task.taskId === taskRecordId.value
    ? currentOnboardingTaskDetail.value : null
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

let pendingTaskAction: 'question' | 'acceptance' | 'verify' | 'events' | null = null

function openTaskGuidance() {
  const action = taskGuidance.value.action
  pendingTaskAction = action === 'question' || action === 'acceptance' || action === 'verify' ? action : null
  void openOnboardingTaskDetail()
}

function openTaskEvents() {
  pendingTaskAction = 'events'
  void openOnboardingTaskDetail()
}

function focusTaskAction() {
  if (!pendingTaskAction || !taskDrawerVisible.value) return
  const drawer = document.querySelector<HTMLElement>('.ai-onboarding-task-drawer')
  if (pendingTaskAction === 'events') {
    const heading = drawer?.querySelector<HTMLElement>('.ai-task-events h3')
    if (!heading) return
    heading.scrollIntoView({ block: 'start' })
    heading.focus({ preventScroll: true })
    pendingTaskAction = null
    return
  }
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

watch(taskDrawerVisible, (visible) => {
  if (visible) return
  pendingTaskAction = null
  taskRecordRequest += 1
  taskRecordMode.value = false
  taskRecordId.value = ''
  taskRecordLoadFailed.value = false
  clearTaskRecord()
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

const closedLoopStage = ref<OnboardingCheckpointStage | null>(null)
const hasActionableTask = computed(() => Boolean(onboardingTask.value
  && !aiCodingExecutionIsTerminal(onboardingTask.value.executionStatus)))
const taskNeedsAttention = computed(() => {
  const status = onboardingTask.value?.executionStatus
  return status === 'READY' || status === 'RUNNING' || status === 'WAITING_USER'
})
const panels = computed(() => resolveSdkAccessWorkbenchPanels({
  sdkState: projectSdkAccessState.value,
  hasTask: Boolean(onboardingTask.value),
  taskNeedsAttention: taskNeedsAttention.value,
  businessConnectionState: businessConnectionState.value,
  hasInstanceRecord: instances.value.length > 0,
  heartbeatReadFailed: instanceRefreshFailed.value,
  closedLoopStage: closedLoopStage.value,
}))
const showDiagnosticPanels = computed(() => shouldShowSdkDiagnosticPanels({
  loading: loading.value,
  sdkState: projectSdkAccessState.value,
  panels: panels.value,
  closedLoopStage: closedLoopStage.value,
}))
const overview = computed(() => resolveSdkAccessOverview({
  loading: loading.value,
  sdkState: projectSdkAccessState.value,
  businessConnectionState: businessConnectionState.value,
  hasTask: Boolean(onboardingTask.value),
  hasActionableTask: hasActionableTask.value,
  heartbeatReadFailed: instanceRefreshFailed.value,
  taskAction: taskGuidance.value.action,
  taskInterrupted: onboardingTask.value?.connection.status === 'TIMED_OUT'
    && taskGuidance.value.action === 'start' && taskGuidance.value.tone === 'warning',
  taskLoadFailed: Boolean(aiTaskLoadError.value) || taskRefreshFailed.value,
}))
const showHandoffAction = computed(() => overview.value.action === 'start' || overview.value.action === 'resume')
const showConnectionSteps = computed(() => showHandoffAction.value && !isClosedLoopInProgress(closedLoopStage.value))
const showOverviewActions = computed(() => (
  overview.value.action === 'check'
  || overview.value.action === 'reload-task'
  || overview.value.action === 'task'
  || (showHandoffAction.value && !showConnectionSteps.value)
  || panels.value.task === 'record'
))

const taskActionLabel = computed(() => ({
  detail: '查看进度',
  question: '查看并回答',
  acceptance: '查看并验收',
  verify: '查看验证',
  none: '',
  start: '',
}[taskGuidance.value.action]))
const taskNeedsFollowUp = computed(() =>
  ['question', 'acceptance', 'verify'].includes(taskGuidance.value.action),
)
const taskProviderIcon = computed(() =>
  onboardingTask.value ? aiCodingProviderIcons[onboardingTask.value.executorProvider] : undefined,
)
const taskEvents = computed(() => currentOnboardingTaskDetail.value?.events || [])
const recentTaskEvents = computed(() => taskEvents.value.slice(-3).reverse())
// The registry returns project instances in descending record-time order.
const latestInstanceRecord = computed(() => instances.value.find((item) => item.lastHeartbeatAt) ?? instances.value[0])
const showOfflineHistory = computed(() => !loading.value && panels.value.heartbeat === 'offline'
  && panels.value.task !== 'expanded' && Boolean(latestInstanceRecord.value))
const offlineActivity = computed(() => buildOfflineSdkActivity(
  latestInstanceRecord.value,
  selfCheckReadiness.value,
  taskEvents.value,
))
const hiddenTaskEventCount = computed(() => taskEvents.value.length - recentTaskEvents.value.length)
const taskResultText = computed(() => {
  if (currentOnboardingTaskDetail.value?.artifacts.length) return '结果已回传，可在任务详情中查看。'
  if (currentOnboardingTaskDetail.value) return '结果尚未回传'
  return aiTaskLoadError.value ? '暂时读不到任务结果。' : '正在读取任务结果…'
})
const emptyTaskActivityText = computed(() => {
  if (currentOnboardingTaskDetail.value) return '暂无任务动态'
  return aiTaskLoadError.value ? '暂时读不到任务动态。' : '正在读取任务动态…'
})

const platformCheckItems = computed(() => {
  const items = selfCheckReadiness.value.length ? selfCheckReadiness.value : checkResult.value?.checks ?? []
  const heartbeatStatus = {
    online: 'PASS',
    offline: 'WARN',
    unavailable: 'PENDING',
    hidden: 'PENDING',
  }[panels.value.heartbeat]
  return items.map((item) => {
    if (item.key !== 'RUNTIME_READY' && item.key !== 'INSTANCE_HEARTBEAT') return item
    return { ...item, status: heartbeatStatus }
  })
})
const hasConversationCheck = computed(() =>
  platformCheckItems.value.some(({ key }) => key === 'E2E_READY' || key === 'EMBED_CONVERSATION_E2E'),
)

const platformCheckLabels: Record<string, string> = {
  CODE_READY: '项目注册与配置',
  RUNTIME_READY: '业务系统在线',
  SDK_CALLBACK_READY: '业务能力同步',
  E2E_READY: '登录后对话',
  PROJECT: '项目已登记',
  REGISTRY_CREDENTIAL: '接入凭据',
  AI_CODING_ACCESS: 'AI 接入权限',
  EMBED_SDK_ARTIFACT: '助手安装包',
  SDK_SYNC_CALLBACK: '业务能力同步',
  INSTANCE_HEARTBEAT: '业务系统在线',
  EMBED_CONVERSATION_E2E: '登录后对话',
}
const platformVerificationPending = computed(() =>
  hasConversationCheck.value && !selfCheckVerified.value && platformCheckItems.value.every((item) => item.status === 'PASS'),
)

const heartbeatPanelVisualState = computed(() =>
  loading.value ? 'loading' : panels.value.heartbeat,
)

const businessHeartbeatLabel = computed(() => {
  if (loading.value) return '正在读取心跳'
  if (instanceRefreshFailed.value) return '心跳读取失败'
  if (businessConnectionState.value === 'connected') return '已在线'
  if (businessConnectionState.value === 'unknown') return '暂时查不到在线状态'
  return instances.value.length ? '未在线' : '还未注册'
})

const overviewEyebrow = computed(() => {
  if (loading.value) return '正在检查接入状态'
  if (businessConnectionState.value === 'connected') return '实时通道已联通'
  if (businessConnectionState.value === 'unknown') return '连接状态待确认'
  return instances.value.length ? '业务系统当前离线' : '等待业务系统接入'
})

const supportedAiTools = [
  { key: 'CURSOR', label: 'Cursor', icon: aiCodingProviderIcons.CURSOR, mask: true },
  { key: 'CLAUDE_CODE', label: 'Claude Code', icon: aiCodingProviderIcons.CLAUDE_CODE, mask: false },
  { key: 'CODEX', label: 'Codex', icon: aiCodingProviderIcons.CODEX, mask: false },
  { key: 'TRAE', label: 'TRAE', icon: aiCodingProviderIcons.TRAE, mask: false },
] as const

const heartbeatRecordLabel = computed(() => ({
  connected: '最近有效心跳',
  disconnected: '最近实例记录',
  unknown: '上次实例记录',
}[businessConnectionState.value]))

const latestHeartbeatRecord = computed(() =>
  // The registry returns project instances in descending record-time order.
  instances.value.find((item) => item.lastHeartbeatAt
    && (businessConnectionState.value !== 'connected' || item.status === 'ONLINE'))?.lastHeartbeatAt,
)

function readinessSource(item: { evidence?: unknown }) {
  const evidence = item.evidence && typeof item.evidence === 'object'
    ? item.evidence as Record<string, unknown>
    : undefined
  const scope = evidence?.scope === 'TASK_WINDOW' ? '当前任务观测窗口'
    : evidence?.scope === 'PROJECT' ? '项目范围' : '来源未标明'
  if (typeof evidence?.observedAt !== 'string' || !evidence.observedAt) return `${scope} · 暂无时间记录`
  const timeLabel = evidence.timeKind === 'LAST_HEARTBEAT' ? '最近心跳'
    : evidence.timeKind === 'LAST_SUCCESSFUL_CALLBACK' ? '最近成功回调' : '记录时间'
  return `${scope} · ${timeLabel} ${formatDateTime(evidence.observedAt)}`
}

watch([projectCode, accessMode], () => { checkDetailsVisible.value = false }, { flush: 'sync' })
watch(projectCode, () => {
  claimScopeGeneration += 1
  closedLoopStage.value = null
  onboardingClaim.value = null
  claimDialogVisible.value = false
  taskDrawerVisible.value = false
  void loadAll()
}, { flush: 'sync' })
onMounted(loadAll)
</script>

<style scoped lang="scss">
@use './styles/SdkAccessWizard.scss';
@use './styles/SdkAccessWizard.ai-coding.figma.scss' as aiCodingFigma;
</style>
