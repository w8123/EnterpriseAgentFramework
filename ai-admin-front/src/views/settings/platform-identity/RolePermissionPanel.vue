<template>
  <section class="role-workbench">
    <!-- 左侧：角色目录 -->
    <LiquidGlassCard
      as="div"
      source="wallpaper"
      class="role-directory"
      role="navigation"
      aria-label="角色目录"
    >
      <header class="role-directory__header">
        <div class="header-title">
          <strong>角色列表</strong>
          <span class="role-count-badge">{{ filteredRoles.length }}</span>
        </div>
        <LiquidGlassButton
          type="primary"
          size="small"
          :icon="Plus"
          class="create-role-btn"
          aria-label="新建自定义角色"
          @click="startCreate"
        >
          新建角色
        </LiquidGlassButton>
      </header>

      <div class="role-search-wrap">
        <LiquidGlassInput
          v-model="roleKeyword"
          clearable
          size="default"
          :prefix-icon="Search"
          placeholder="搜索角色名称或编码"
          aria-label="搜索角色"
        />
      </div>

      <LiquidGlassNav class="role-kind-filter" aria-label="角色类型筛选">
        <button
          v-for="tab in roleKindTabs"
          :key="tab.value"
          type="button"
          :aria-pressed="roleKindFilter === tab.value"
          @click="roleKindFilter = tab.value"
        >
          {{ tab.label }} <span>{{ tab.count }}</span>
        </button>
      </LiquidGlassNav>

      <div v-loading="loading" class="role-list">
        <button
          v-for="role in filteredRoles"
          :key="role.id"
          type="button"
          class="role-item"
          :class="{
            'is-active': !creating && selectedRoleId === role.id,
            'glass-surface-selection': !creating && selectedRoleId === role.id,
            'is-system': isBuiltInSystemRole(role),
          }"
          :aria-pressed="!creating && selectedRoleId === role.id"
          @click="selectRole(role)"
        >
          <span class="role-item__icon" :class="isBuiltInSystemRole(role) ? 'system' : 'custom'">
            <el-icon><Lock v-if="isBuiltInSystemRole(role)" /><UserFilled v-else /></el-icon>
          </span>

          <span class="role-item__body">
            <span class="role-item__title-row">
              <strong class="role-item__name">{{ role.roleName }}</strong>
            </span>
            <small class="role-item__code">
              {{ role.roleCode }} · {{ roleScopeShortLabel(role) }}
            </small>
          </span>

          <span class="role-item__tags">
            <el-tag
              :type="isBuiltInSystemRole(role) ? 'warning' : 'primary'"
              size="small"
              effect="plain"
              class="type-tag"
            >
              {{ isBuiltInSystemRole(role) ? '内置' : '自定义' }}
            </el-tag>
            <span v-if="role.status === 'INACTIVE'" class="inactive-dot" title="已停用" />
          </span>
        </button>

        <el-empty v-if="!filteredRoles.length" description="未找到匹配角色" :image-size="64" />
      </div>
      <p class="role-directory__hint">内置角色系统只读，可复制后按需调整。</p>
    </LiquidGlassCard>

    <!-- 右侧：角色详情与权限矩阵 -->
    <LiquidGlassCard as="div" source="wallpaper" class="role-detail">
      <template v-if="selectedRole || creating">
        <!-- 头部标题区 -->
        <header class="role-detail__header">
          <div class="header-main">
            <div class="title-row">
              <h2 class="role-title">{{ creating ? '新建自定义角色' : selectedRole?.roleName }}</h2>
              <el-tag
                v-if="selectedRole"
                :type="isReadOnly ? 'warning' : 'primary'"
                effect="plain"
                class="role-kind-tag"
              >
                {{ isReadOnly ? '系统预置 · 只读' : '自定义角色' }}
              </el-tag>
              <el-tag
                v-if="selectedRole"
                :type="scopeTagType(selectedRole.roleCode)"
                size="small"
                effect="plain"
              >
                {{ availableScopeLabel(selectedRole) }}
              </el-tag>
              <el-tag
                v-if="selectedRole"
                :type="selectedRole.status === 'ACTIVE' ? 'success' : 'info'"
                size="small"
                effect="light"
              >
                {{ selectedRole.status === 'ACTIVE' ? '启用中' : '已停用' }}
              </el-tag>
            </div>
            <p class="role-subtitle">
              <template v-if="creating">
                创建自定义角色后可在「组织与人员」按项目或全局范围分配。仅含独立资源相关权限的角色还可按独立资源分配。
              </template>
              <template v-else-if="isReadOnly">
                {{ selectedRole?.description || '系统预置角色，权限基线与适用范围由平台统一维护。' }}
              </template>
              <template v-else>调整角色信息与权限矩阵，保存后对已关联账号实时生效。</template>
            </p>
          </div>

          <div class="header-side">
            <div v-if="selectedRole && !creating" class="role-stats-capsules">
              <div class="stat-capsule" title="当前绑定此角色的平台账号数量">
                <span class="capsule-label">关联账号</span>
                <strong class="capsule-value">{{ selectedRole.userCount }}</strong>
              </div>
              <div class="stat-capsule" title="针对该角色的授权记录总数">
                <span class="capsule-label">授权记录</span>
                <strong class="capsule-value">{{ selectedRole.grantCount }}</strong>
              </div>
            </div>

            <div v-if="selectedRole && !creating" class="header-actions">
              <LiquidGlassButton
                size="small"
                :icon="CopyDocument"
                aria-label="复制当前角色为自定义角色"
                @click="copyRoleAsCustom(selectedRole)"
              >
                复制角色
              </LiquidGlassButton>
              <LiquidGlassSelect
                v-if="comparableRoles.length"
                v-model="compareRoleIdModel"
                class="compare-role-select"
                dropdown-title="对比其他角色"
                aria-label="对比角色"
              >
                <el-option label="对比其他角色" :value="0" />
                <el-option
                  v-for="candidate in comparableRoles"
                  :key="candidate.id"
                  :label="`对比：${candidate.roleName}`"
                  :value="candidate.id"
                />
              </LiquidGlassSelect>
            </div>
          </div>
        </header>

        <!-- 停用告警 -->
        <LiquidGlassNotice
          v-if="selectedRole?.status === 'INACTIVE'"
          type="warning"
          title="该角色已停用：新授权将无法分配此角色，已有绑定账号保留以备安全审计。"
          source="backdrop"
          class="notice-bar"
        />

        <!-- 系统角色元数据摘要 -->
        <section v-if="isReadOnly && selectedRole" class="role-meta-summary" aria-label="角色基本信息">
          <div class="meta-item">
            <span class="meta-label">角色编码</span>
            <div class="meta-value-code">
              <code>{{ selectedRole.roleCode }}</code>
              <el-tooltip content="复制角色编码" placement="top">
                <LiquidGlassButton
                  circle
                  size="small"
                  :icon="CopyDocument"
                  aria-label="复制角色编码"
                  @click="copyCode(selectedRole.roleCode)"
                />
              </el-tooltip>
            </div>
          </div>
          <div class="meta-item">
            <span class="meta-label">授权范围约束</span>
            <span class="meta-badge-text">{{ scopeConstraintDescription(selectedRole.roleCode) }}</span>
          </div>
          <div class="meta-item">
            <span class="meta-label">维护机制</span>
            <span class="meta-badge-text">平台基线统一维护 · 只读</span>
          </div>
        </section>

        <!-- 编辑/创建表单 -->
        <el-form v-else label-position="top" class="role-form">
          <div class="role-form__grid">
            <el-form-item label="角色编码" required>
              <LiquidGlassInput
                v-model="roleForm.roleCode"
                :disabled="!creating"
                maxlength="64"
                placeholder="例如 DATA_ANALYST"
                @input="roleForm.roleCode = roleForm.roleCode.toUpperCase()"
              />
            </el-form-item>
            <el-form-item label="角色名称" required>
              <LiquidGlassInput v-model="roleForm.roleName" maxlength="128" placeholder="例如 数据分析师" />
            </el-form-item>
            <el-form-item class="description-field" label="角色说明">
              <el-input
                v-model="roleForm.description"
                type="textarea"
                :rows="2"
                maxlength="512"
                show-word-limit
                placeholder="说明角色职责边界与适用团队或项目场景..."
              />
            </el-form-item>
            <el-form-item label="角色状态">
              <el-radio-group v-model="roleForm.status">
                <el-radio-button value="ACTIVE">正常启用</el-radio-button>
                <el-radio-button value="INACTIVE">停用该角色</el-radio-button>
              </el-radio-group>
            </el-form-item>
          </div>
        </el-form>

        <!-- 权限矩阵 / 分类明细 / 角色对比 -->
        <section class="permission-section" aria-label="角色权限">
          <div class="permission-heading">
            <div class="permission-title-wrap">
              <h3>
                <template v-if="compareRole">与「{{ compareRole.roleName }}」权限对比</template>
                <template v-else>{{ isReadOnly ? '操作权限矩阵' : '权限矩阵配置' }}</template>
              </h3>
              <span v-if="!compareRole" class="selected-summary">
                已包含 <em>{{ roleForm.permissionIds.length }}</em> / {{ permissions.length }} 项
              </span>
              <span v-else class="selected-summary">
                共 <em>{{ roleDiffCount }}</em> 项差异 / {{ permissions.length }} 项权限
              </span>
              <span v-if="!compareRole" class="matrix-legend" aria-label="权限图例">
                <span class="legend-item"><i class="legend-dot is-granted" />已授予</span>
                <span class="legend-item"><i class="legend-dot is-risky" />高风险授权</span>
                <span class="legend-item"><i class="legend-dot is-system" />仅限系统</span>
              </span>
            </div>

            <div class="heading-controls">
              <template v-if="compareRole">
                <LiquidGlassNav class="view-mode-switch" aria-label="对比展示范围">
                  <button
                    type="button"
                    :aria-pressed="compareOnlyDiff"
                    @click="compareOnlyDiff = true"
                  >
                    仅看差异 <span>{{ roleDiffCount }}</span>
                  </button>
                  <button
                    type="button"
                    :aria-pressed="!compareOnlyDiff"
                    @click="compareOnlyDiff = false"
                  >
                    全部权限 <span>{{ permissions.length }}</span>
                  </button>
                </LiquidGlassNav>
                <button type="button" class="text-action" @click="compareRoleId = null">退出对比</button>
              </template>
              <template v-else>
                <LiquidGlassNav class="view-mode-switch" aria-label="权限视图切换">
                  <button
                    type="button"
                    :aria-pressed="viewMode === 'MATRIX'"
                    @click="viewMode = 'MATRIX'"
                  >
                    权限矩阵
                  </button>
                  <button
                    type="button"
                    :aria-pressed="viewMode === 'LIST'"
                    @click="viewMode = 'LIST'"
                  >
                    分类明细
                  </button>
                </LiquidGlassNav>
                <button
                  v-if="viewMode === 'LIST' && filteredPermissionGroups.length"
                  type="button"
                  class="text-action"
                  @click="toggleAllGroups"
                >
                  {{ allGroupsCollapsed ? '全部展开' : '全部收起' }}
                </button>
              </template>
            </div>
          </div>

          <!-- 业务分类筛选条 -->
          <div v-if="availableCategoryTabs.length > 1" class="category-filter-bar" role="group" aria-label="权限业务分类">
            <button
              v-for="cat in availableCategoryTabs"
              :key="cat.key"
              type="button"
              class="category-pill"
              :class="{ 'is-active': selectedCategory === cat.key }"
              :aria-pressed="selectedCategory === cat.key"
              @click="selectedCategory = cat.key"
            >
              <span>{{ cat.label }}</span>
              <small>{{ cat.selectedCount }}/{{ cat.totalCount }}</small>
            </button>
          </div>

          <div class="permission-toolbar">
            <LiquidGlassNav v-if="!compareRole" class="scope-switch" aria-label="权限包含状态">
              <button
                v-for="scope in permissionScopes"
                :key="scope.value"
                type="button"
                :aria-pressed="permissionFilterScope === scope.value"
                @click="permissionFilterScope = scope.value"
              >
                {{ scope.label }} <span>{{ scope.count }}</span>
              </button>
            </LiquidGlassNav>

            <LiquidGlassInput
              v-model="permissionKeyword"
              clearable
              :prefix-icon="Search"
              placeholder="搜索分类、功能模块、权限名称或编码"
              aria-label="搜索权限"
              class="permission-search-input"
            />
          </div>

          <div v-if="!isReadOnly && !compareRole" class="quick-actions">
            <LiquidGlassButton size="small" @click="selectAllCurrentFiltered">全选筛选结果</LiquidGlassButton>
            <LiquidGlassButton size="small" @click="clearAllSelected">清空已选</LiquidGlassButton>
            <span>仅可勾选允许分配给自定义角色的权限；点击模块名称可整行切换。</span>
          </div>

          <!-- 模式一：角色权限差异对比视图（参考 role.html） -->
          <div v-if="compareRole && selectedRole" class="permission-scroll-area compare-wrap">
            <table v-if="filteredCompareRows.length" class="compare-table" aria-label="角色权限差异对比表">
              <thead>
                <tr>
                  <th>业务分类 / 模块</th>
                  <th>权限项</th>
                  <th>{{ selectedRole.roleName }}</th>
                  <th>{{ compareRole.roleName }}</th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="item in filteredCompareRows"
                  :key="item.classified.permission.id"
                  :class="{ 'is-diff': item.isDiff }"
                >
                  <td class="compare-domain-cell">
                    <span class="compare-cat">{{ item.classified.categoryLabel }}</span>
                    <small>{{ item.classified.moduleLabel }}</small>
                  </td>
                  <td class="compare-perm-cell">
                    <div class="compare-perm-title">
                      <span>{{ item.classified.permission.permissionName }}</span>
                      <span v-if="item.classified.isHighRisk" class="risk-tag">高风险</span>
                    </div>
                    <code>{{ item.classified.permission.permissionCode }}</code>
                  </td>
                  <td>
                    <span class="compare-state" :class="{ 'is-granted': item.currentGranted, 'is-risky': item.currentGranted && item.classified.isHighRisk }">
                      {{ item.currentGranted ? '已包含' : '未包含' }}
                    </span>
                  </td>
                  <td>
                    <span class="compare-state" :class="{ 'is-granted': item.targetGranted, 'is-risky': item.targetGranted && item.classified.isHighRisk }">
                      {{ item.targetGranted ? '已包含' : '未包含' }}
                    </span>
                  </td>
                </tr>
              </tbody>
            </table>
            <el-empty
              v-else
              :description="compareOnlyDiff ? '两个角色在当前筛选条件下没有权限差异' : '没有符合当前筛选条件的权限项'"
              :image-size="60"
            />
          </div>

          <!-- 模式二：分类角色权限矩阵（默认） -->
          <div v-else-if="viewMode === 'MATRIX'" class="permission-scroll-area matrix-container">
            <template v-if="matrixView.sections.length">
              <div v-if="hasAnyMatrixModules" class="matrix-table-shell">
                <table class="permission-matrix-table" aria-label="功能模块操作权限矩阵">
                  <thead>
                    <tr>
                      <th class="module-col">功能模块</th>
                      <th
                        v-for="col in matrixView.activeColumns"
                        :key="col.key"
                        :class="{ 'is-risky-col': col.risky }"
                      >
                        {{ col.label }}
                      </th>
                    </tr>
                  </thead>
                  <tbody>
                    <template v-for="section in matrixView.sections" :key="section.category.key">
                      <tr v-if="section.modules.length" class="matrix-category-band">
                        <td :colspan="matrixView.activeColumns.length + 1">
                          <div class="category-band-inner">
                            <div class="category-band-title">
                              <strong>{{ section.category.label }}</strong>
                              <span class="category-band-desc">{{ section.category.description }}</span>
                            </div>
                            <div class="category-band-actions">
                              <span class="group-badge">
                                已含 {{ selectedCount(section.allPermissions) }} / {{ section.allPermissions.length }}
                              </span>
                              <button
                                v-if="!isReadOnly && hasAssignablePermissions(section.allPermissions)"
                                type="button"
                                class="text-action category-toggle-btn"
                                @click="toggleGroupSelection(section.allPermissions)"
                              >
                                {{ isGroupSelected(section.allPermissions) ? '取消本类' : '全选本类' }}
                              </button>
                            </div>
                          </div>
                        </td>
                      </tr>

                      <tr
                        v-for="mod in section.modules"
                        :key="mod.moduleKey"
                        class="matrix-module-row"
                      >
                        <td class="module-cell">
                          <button
                            v-if="!isReadOnly && hasAssignablePermissions(mod.permissions)"
                            type="button"
                            class="module-bulk-btn"
                            title="选择或取消整行模块权限"
                            @click="toggleGroupSelection(mod.permissions)"
                          >
                            <strong>{{ mod.moduleLabel }}</strong>
                            <small>{{ selectedCount(mod.permissions) }}/{{ mod.permissions.length }}</small>
                          </button>
                          <div v-else class="module-readonly-title">
                            <strong>{{ mod.moduleLabel }}</strong>
                            <small>{{ selectedCount(mod.permissions) }}/{{ mod.permissions.length }}</small>
                          </div>
                        </td>

                        <td
                          v-for="col in matrixView.activeColumns"
                          :key="col.key"
                          class="matrix-action-cell"
                        >
                          <template v-if="mod.cells[col.key]">
                            <el-tooltip
                              :content="`${mod.cells[col.key]!.permission.permissionName} (${mod.cells[col.key]!.permission.permissionCode})`"
                              placement="top"
                              :show-after="280"
                            >
                              <div class="matrix-cell-control">
                                <template v-if="isReadOnly">
                                  <span
                                    v-if="isPermissionChecked(mod.cells[col.key]!.permission.id)"
                                    class="matrix-tick"
                                    :class="{ 'is-warning': mod.cells[col.key]!.isHighRisk }"
                                    :aria-label="`${mod.cells[col.key]!.permission.permissionName}：已包含`"
                                  >
                                    <el-icon><Check /></el-icon>
                                  </span>
                                  <span
                                    v-else
                                    class="matrix-box"
                                    :aria-label="`${mod.cells[col.key]!.permission.permissionName}：未包含`"
                                  />
                                </template>
                                <el-checkbox
                                  v-else
                                  :model-value="isPermissionChecked(mod.cells[col.key]!.permission.id)"
                                  :disabled="!canAssignPermission(mod.cells[col.key]!.permission)"
                                  :aria-label="`${mod.cells[col.key]!.permission.permissionName} (${mod.cells[col.key]!.permission.permissionCode})`"
                                  @change="togglePermission(mod.cells[col.key]!.permission.id)"
                                />
                              </div>
                            </el-tooltip>
                          </template>
                          <span v-else class="matrix-na" aria-hidden="true">—</span>
                        </td>
                      </tr>
                    </template>
                  </tbody>
                </table>
              </div>

              <!-- 专项与高风险治理权限区（参考 matrix.html 特殊权限） -->
              <section
                v-if="specialSections.length"
                class="special-permissions-block"
                aria-label="专项与高风险权限"
              >
                <div class="special-block-header">
                  <h4>专项与高风险治理权限</h4>
                  <span>细粒度凭证、审批、合规及系统保留权限</span>
                </div>

                <div
                  v-for="section in specialSections"
                  :key="`special-${section.category.key}`"
                  class="special-category-group"
                >
                  <div class="special-category-title">
                    <strong>{{ section.category.label }}</strong>
                    <button
                      v-if="!isReadOnly && hasAssignablePermissions(section.specialItems.map((i) => i.permission))"
                      type="button"
                      class="text-action"
                      @click="toggleGroupSelection(section.specialItems.map((i) => i.permission))"
                    >
                      {{
                        isGroupSelected(section.specialItems.map((i) => i.permission))
                          ? '取消本组专项'
                          : '全选本组专项'
                      }}
                    </button>
                  </div>

                  <div class="special-grid">
                    <div
                      v-for="item in section.specialItems"
                      :key="item.permission.id"
                      class="special-item permission-row"
                      :class="{
                        'is-selected': isPermissionChecked(item.permission.id),
                        'is-readonly': isReadOnly,
                        'is-risky': item.isHighRisk,
                      }"
                    >
                      <div class="special-item__main">
                        <template v-if="isReadOnly">
                          <span
                            v-if="isPermissionChecked(item.permission.id)"
                            class="matrix-tick"
                            :class="{ 'is-warning': item.isHighRisk }"
                            aria-hidden="true"
                          >
                            <el-icon><Check /></el-icon>
                          </span>
                          <span v-else class="matrix-box" aria-hidden="true" />
                          <span class="permission-name">{{ item.permission.permissionName }}</span>
                        </template>
                        <el-checkbox
                          v-else
                          :model-value="isPermissionChecked(item.permission.id)"
                          :disabled="!canAssignPermission(item.permission)"
                          :aria-label="item.permission.permissionName"
                          @change="togglePermission(item.permission.id)"
                        >
                          <span class="permission-name">{{ item.permission.permissionName }}</span>
                        </el-checkbox>
                      </div>

                      <div class="special-item__meta">
                        <code class="permission-code">{{ item.permission.permissionCode }}</code>
                        <div class="special-item__badges">
                          <span v-if="item.isHighRisk && !item.permission.reservedForSystemRole" class="risk-tag">高风险</span>
                          <span
                            class="permission-status"
                            :class="{ 'is-included': isPermissionChecked(item.permission.id) }"
                          >
                            <template v-if="!isReadOnly && item.permission.reservedForSystemRole">
                              <el-icon aria-hidden="true"><Lock /></el-icon>仅限系统
                            </template>
                            <template v-else>{{ isPermissionChecked(item.permission.id) ? '已包含' : '未包含' }}</template>
                          </span>
                        </div>
                      </div>
                    </div>
                  </div>
                </div>
              </section>
            </template>

            <el-empty
              v-else
              description="没有符合当前筛选条件的权限项"
              :image-size="60"
            />
          </div>

          <!-- 模式三：分类分组明细列表（完整保留既有分组展开/收起与逐条说明体验） -->
          <div v-else class="permission-scroll-area permission-groups">
            <section
              v-for="group in filteredPermissionGroups"
              :key="group.resourceType"
              class="permission-group"
            >
              <header class="group-header">
                <button
                  type="button"
                  class="group-disclosure"
                  :aria-expanded="!collapsedGroups.has(group.resourceType)"
                  :aria-controls="`${permissionListId}-${group.resourceType}`"
                  @click="toggleGroup(group.resourceType)"
                >
                  <el-icon
                    class="group-chevron"
                    :class="{ 'is-collapsed': collapsedGroups.has(group.resourceType) }"
                    aria-hidden="true"
                  ><ArrowDown /></el-icon>
                  <span class="group-category-tag">{{ group.categoryLabel }}</span>
                  <span class="group-name">{{ group.label }}</span>
                  <code v-if="group.label !== group.resourceType" class="group-code">{{
                    group.resourceType
                  }}</code>
                  <span class="group-badge">
                    已含 {{ selectedCount(group.permissions) }} / {{ group.permissions.length }}
                  </span>
                </button>
                <button
                  v-if="!isReadOnly && hasAssignablePermissions(group.permissions)"
                  type="button"
                  class="text-action group-toggle-btn"
                  @click="toggleGroupSelection(group.permissions)"
                >
                  {{ isGroupSelected(group.permissions) ? '取消本组' : '全选本组' }}
                </button>
              </header>

              <div
                :id="`${permissionListId}-${group.resourceType}`"
                v-show="!collapsedGroups.has(group.resourceType)"
                class="permission-rows"
              >
                <div
                  v-for="permission in group.permissions"
                  :key="permission.id"
                  class="permission-row"
                  :class="{
                    'is-selected': isPermissionChecked(permission.id),
                    'is-readonly': isReadOnly,
                  }"
                >
                  <div class="permission-identity">
                    <div class="permission-label">
                      <template v-if="isReadOnly">
                        <el-icon
                          class="permission-indicator"
                          :class="{ 'is-included': isPermissionChecked(permission.id) }"
                          aria-hidden="true"
                        >
                          <Check v-if="isPermissionChecked(permission.id)" /><Minus v-else />
                        </el-icon>
                        <span class="permission-name">{{ permission.permissionName }}</span>
                      </template>
                      <el-checkbox
                        v-else
                        :model-value="isPermissionChecked(permission.id)"
                        :disabled="!canAssignPermission(permission)"
                        :aria-label="permission.permissionName"
                        @change="togglePermission(permission.id)"
                      ><span class="permission-name">{{ permission.permissionName }}</span></el-checkbox>
                      <span v-if="isHighRiskPermission(permission)" class="risk-tag">高风险</span>
                    </div>
                    <p v-if="permission.description" class="permission-desc">{{ permission.description }}</p>
                  </div>
                  <code class="permission-code">{{ permission.permissionCode }}</code>
                  <span
                    class="permission-status"
                    :class="{ 'is-included': isPermissionChecked(permission.id) }"
                  >
                    <template v-if="!isReadOnly && permission.reservedForSystemRole">
                      <el-icon aria-hidden="true"><Lock /></el-icon>仅限系统
                    </template>
                    <template v-else>{{ isPermissionChecked(permission.id) ? '已包含' : '未包含' }}</template>
                  </span>
                </div>
              </div>
            </section>

            <el-empty
              v-if="!filteredPermissionGroups.length"
              description="没有符合当前筛选条件的权限项"
              :image-size="60"
            />
          </div>
        </section>

        <!-- 底部保存/取消栏（仅可编辑模式） -->
        <footer v-if="!isReadOnly" class="role-actions">
          <div class="role-actions__hint">
            <span>保存后将立即更新角色配置，已有绑定账号将自动按各自授权范围继承更新后的权限。</span>
          </div>
          <div class="role-actions__buttons">
            <LiquidGlassButton v-if="creating" @click="cancelCreate">取消</LiquidGlassButton>
            <LiquidGlassButton type="primary" :loading="saving" @click="saveRole">
              {{ creating ? '创建角色' : '保存角色变更' }}
            </LiquidGlassButton>
          </div>
        </footer>
      </template>

      <el-empty v-else description="请在左侧选择角色查看其详细权限矩阵" />
    </LiquidGlassCard>
  </section>
</template>

<script setup lang="ts">
import { computed, reactive, ref, useId, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  ArrowDown,
  Check,
  CopyDocument,
  Lock,
  Minus,
  Plus,
  Search,
  UserFilled,
} from '@element-plus/icons-vue'
import {
  createPlatformRole,
  updatePlatformRole,
  type PlatformPermissionView,
  type PlatformRoleManagementView,
} from '@/api/platformAuth'
import {
  LiquidGlassButton,
  LiquidGlassCard,
  LiquidGlassInput,
  LiquidGlassNav,
  LiquidGlassNotice,
  LiquidGlassSelect,
} from '@/components/common/liquid-glass'
import {
  isBuiltInSystemRole,
  isReservedSystemRoleCode,
  normalizeRoleCode,
  resolveRoleScopePolicy,
  roleScopePolicyLabel,
  supportsIndependentScope,
} from '@/utils/platformUserGrants'
import {
  PERMISSION_CATEGORIES,
  buildCategorizedPermissionGroups,
  buildCategorizedPermissionMatrix,
  classifyPermission,
  canAssignPermission,
  isHighRiskPermission,
  matchesPermissionSearch,
  type PermissionCategoryKey,
} from './RolePermissionMatrix'

const props = defineProps<{
  roles: PlatformRoleManagementView[]
  permissions: PlatformPermissionView[]
  loading: boolean
}>()

const emit = defineEmits<{ changed: [] }>()

const roleKeyword = ref('')
const roleKindFilter = ref<'ALL' | 'SYSTEM' | 'CUSTOM'>('ALL')
const permissionKeyword = ref('')
const permissionFilterScope = ref<'ALL' | 'SELECTED' | 'UNSELECTED'>('ALL')
const selectedCategory = ref<'ALL' | PermissionCategoryKey>('ALL')
const viewMode = ref<'MATRIX' | 'LIST'>('MATRIX')
const compareRoleId = ref<number | null>(null)
const compareOnlyDiff = ref(true)

const selectedRoleId = ref<number | null>(null)
const createdRole = ref<PlatformRoleManagementView | null>(null)
const creating = ref(false)
const saving = ref(false)
const permissionListId = useId()
const collapsedGroups = ref(new Set<string>())

const roleForm = reactive({
  roleCode: '',
  roleName: '',
  description: '',
  status: 'ACTIVE' as 'ACTIVE' | 'INACTIVE',
  permissionIds: [] as number[],
})

const selectedRole = computed(
  () =>
    props.roles.find((role) => role.id === selectedRoleId.value) ??
    (createdRole.value?.id === selectedRoleId.value ? createdRole.value : null),
)

const isReadOnly = computed(() => !creating.value && isBuiltInSystemRole(selectedRole.value))

const compareRoleIdModel = computed<number>({
  get: () => compareRoleId.value ?? 0,
  set: (value) => {
    compareRoleId.value = value > 0 ? value : null
  },
})

const comparableRoles = computed(() =>
  props.roles.filter((role) => role.id !== selectedRole.value?.id),
)

const compareRole = computed(() =>
  compareRoleId.value != null
    ? props.roles.find((role) => role.id === compareRoleId.value) ?? null
    : null,
)

const roleKindTabs = computed(() => {
  const systemCount = props.roles.filter((role) => isBuiltInSystemRole(role)).length
  const customCount = props.roles.length - systemCount
  return [
    { value: 'ALL' as const, label: '全部', count: props.roles.length },
    { value: 'SYSTEM' as const, label: '内置', count: systemCount },
    { value: 'CUSTOM' as const, label: '自定义', count: customCount },
  ]
})

const filteredRoles = computed(() => {
  const term = roleKeyword.value.trim().toLowerCase()
  return props.roles.filter((role) => {
    const builtIn = isBuiltInSystemRole(role)
    if (roleKindFilter.value === 'SYSTEM' && !builtIn) return false
    if (roleKindFilter.value === 'CUSTOM' && builtIn) return false
    if (!term) return true
    return [role.roleCode, role.roleName, role.description, availableScopeLabel(role)]
      .some((value) => value?.toLowerCase().includes(term))
  })
})

const classifiedPermissions = computed(() => props.permissions.map((permission) => classifyPermission(permission)))

const availableCategoryTabs = computed(() => {
  const selectedSet = new Set(roleForm.permissionIds)
  const counts = new Map<PermissionCategoryKey, { total: number; selected: number }>()
  for (const item of classifiedPermissions.value) {
    const entry = counts.get(item.categoryKey) ?? { total: 0, selected: 0 }
    entry.total += 1
    if (selectedSet.has(item.permission.id)) entry.selected += 1
    counts.set(item.categoryKey, entry)
  }

  const tabs: Array<{
    key: 'ALL' | PermissionCategoryKey
    label: string
    totalCount: number
    selectedCount: number
  }> = [
    {
      key: 'ALL',
      label: '全部分类',
      totalCount: props.permissions.length,
      selectedCount: props.permissions.filter((p) => selectedSet.has(p.id)).length,
    },
  ]

  for (const cat of PERMISSION_CATEGORIES) {
    const stat = counts.get(cat.key)
    if (stat && stat.total > 0) {
      tabs.push({
        key: cat.key,
        label: cat.label,
        totalCount: stat.total,
        selectedCount: stat.selected,
      })
    }
  }
  return tabs
})

const categoryScopedPermissions = computed(() =>
  selectedCategory.value === 'ALL'
    ? classifiedPermissions.value
    : classifiedPermissions.value.filter((item) => item.categoryKey === selectedCategory.value),
)

const permissionScopes = computed(() => {
  const selectedSet = new Set(roleForm.permissionIds)
  const total = categoryScopedPermissions.value.length
  const selected = categoryScopedPermissions.value.filter((item) =>
    selectedSet.has(item.permission.id),
  ).length
  return [
    { value: 'ALL' as const, label: '全部', count: total },
    { value: 'SELECTED' as const, label: '已包含', count: selected },
    { value: 'UNSELECTED' as const, label: '未包含', count: Math.max(0, total - selected) },
  ]
})

const filteredClassifiedPermissions = computed(() => {
  const term = permissionKeyword.value.trim().toLowerCase()
  const selectedSet = new Set(roleForm.permissionIds)

  return categoryScopedPermissions.value.filter((item) => {
    if (permissionFilterScope.value === 'SELECTED' && !selectedSet.has(item.permission.id)) {
      return false
    }
    if (permissionFilterScope.value === 'UNSELECTED' && selectedSet.has(item.permission.id)) {
      return false
    }
    return matchesPermissionSearch(item, term)
  })
})

const matrixView = computed(() => buildCategorizedPermissionMatrix(filteredClassifiedPermissions.value))

const hasAnyMatrixModules = computed(() =>
  matrixView.value.sections.some((section) => section.modules.length > 0),
)

const specialSections = computed(() =>
  matrixView.value.sections.filter((section) => section.specialItems.length > 0),
)

const filteredPermissionGroups = computed(() =>
  buildCategorizedPermissionGroups(filteredClassifiedPermissions.value.map((item) => item.permission)),
)

const allCompareRows = computed(() => {
  if (!compareRole.value) return []
  const currentSet = new Set(roleForm.permissionIds)
  const targetSet = new Set(compareRole.value.permissionIds)
  return classifiedPermissions.value.map((classified) => {
    const currentGranted = currentSet.has(classified.permission.id)
    const targetGranted = targetSet.has(classified.permission.id)
    return {
      classified,
      currentGranted,
      targetGranted,
      isDiff: currentGranted !== targetGranted,
    }
  })
})

const roleDiffCount = computed(() => allCompareRows.value.filter((item) => item.isDiff).length)

const filteredCompareRows = computed(() => {
  const term = permissionKeyword.value.trim().toLowerCase()
  return allCompareRows.value.filter((row) => {
    if (selectedCategory.value !== 'ALL' && row.classified.categoryKey !== selectedCategory.value) {
      return false
    }
    if (compareOnlyDiff.value && !row.isDiff) return false
    return matchesPermissionSearch(row.classified, term)
  })
})

const allGroupsCollapsed = computed(
  () =>
    filteredPermissionGroups.value.length > 0 &&
    filteredPermissionGroups.value.every((group) => collapsedGroups.value.has(group.resourceType)),
)

watch([permissionKeyword, permissionFilterScope, selectedCategory], () => collapsedGroups.value.clear())

watch(
  () => props.roles,
  (roles) => {
    if (creating.value) return
    const current = roles.find((role) => role.id === selectedRoleId.value)
    if (!current && createdRole.value?.id === selectedRoleId.value) return
    selectRole(current ?? roles[0] ?? null)
  },
  { immediate: true },
)

function availableScopeLabel(role: PlatformRoleManagementView): string {
  return supportsIndependentScope(role) ? '项目 / 全局 / 独立资源' : roleScopePolicyLabel(role.roleCode)
}

function roleScopeShortLabel(role: PlatformRoleManagementView): string {
  if (supportsIndependentScope(role)) return '项目/全局/独立资源'
  const policy = resolveRoleScopePolicy(role.roleCode)
  if (policy === 'GLOBAL_ONLY') return '仅全局'
  if (policy === 'PROJECT_ONLY') return '仅项目'
  return '项目/全局'
}

function scopeTagType(roleCode?: string | null): 'danger' | 'warning' | 'info' {
  const policy = resolveRoleScopePolicy(roleCode)
  if (policy === 'GLOBAL_ONLY') return 'danger'
  if (policy === 'PROJECT_ONLY') return 'warning'
  return 'info'
}

function scopeConstraintDescription(roleCode?: string | null): string {
  const policy = resolveRoleScopePolicy(roleCode)
  if (policy === 'GLOBAL_ONLY') return '仅支持平台全局（跨全部业务系统）'
  if (policy === 'PROJECT_ONLY') return '仅限授权到指定业务系统项目范围'
  return '默认按指定项目授权，也可显式授予全部项目'
}

function toggleGroup(resourceType: string) {
  if (collapsedGroups.value.has(resourceType)) collapsedGroups.value.delete(resourceType)
  else collapsedGroups.value.add(resourceType)
}

function toggleAllGroups() {
  collapsedGroups.value = allGroupsCollapsed.value
    ? new Set()
    : new Set(filteredPermissionGroups.value.map((group) => group.resourceType))
}

function isPermissionChecked(permissionId: number): boolean {
  return roleForm.permissionIds.includes(permissionId)
}

function hasAssignablePermissions(groupPermissions: readonly PlatformPermissionView[]): boolean {
  return groupPermissions.some(canAssignPermission)
}

function togglePermission(permissionId: number) {
  const permission = props.permissions.find(item => item.id === permissionId)
  if (isReadOnly.value || !permission || !canAssignPermission(permission)) return
  const index = roleForm.permissionIds.indexOf(permissionId)
  if (index >= 0) {
    roleForm.permissionIds.splice(index, 1)
  } else {
    roleForm.permissionIds.push(permissionId)
  }
}

function isGroupSelected(groupPermissions: readonly PlatformPermissionView[]) {
  const available = groupPermissions.filter(canAssignPermission)
  return available.length > 0 && available.every((permission) => isPermissionChecked(permission.id))
}

function toggleGroupSelection(groupPermissions: readonly PlatformPermissionView[]) {
  if (isReadOnly.value) return
  const availablePermissions = groupPermissions.filter(canAssignPermission)
  if (!availablePermissions.length) return
  const allSelected = availablePermissions.every((p) => roleForm.permissionIds.includes(p.id))

  if (allSelected) {
    const removeIds = new Set(availablePermissions.map((p) => p.id))
    roleForm.permissionIds = roleForm.permissionIds.filter((id) => !removeIds.has(id))
  } else {
    const currentSet = new Set(roleForm.permissionIds)
    availablePermissions.forEach((p) => currentSet.add(p.id))
    roleForm.permissionIds = [...currentSet]
  }
}

function selectAllCurrentFiltered() {
  if (isReadOnly.value) return
  const currentSet = new Set(roleForm.permissionIds)
  filteredClassifiedPermissions.value.forEach((item) => {
    if (canAssignPermission(item.permission)) {
      currentSet.add(item.permission.id)
    }
  })
  roleForm.permissionIds = [...currentSet]
}

function clearAllSelected() {
  if (isReadOnly.value) return
  const selectable = new Set(props.permissions.filter(canAssignPermission).map(p => p.id))
  roleForm.permissionIds = roleForm.permissionIds.filter(id => !selectable.has(id))
}

function applyRole(role: PlatformRoleManagementView) {
  Object.assign(roleForm, {
    roleCode: role.roleCode,
    roleName: role.roleName,
    description: role.description || '',
    status: role.status as 'ACTIVE' | 'INACTIVE',
    permissionIds: [...role.permissionIds],
  })
}

function selectRole(role: PlatformRoleManagementView | null) {
  createdRole.value = null
  creating.value = false
  compareRoleId.value = null
  selectedRoleId.value = role?.id ?? null
  permissionKeyword.value = ''
  permissionFilterScope.value = 'ALL'
  selectedCategory.value = 'ALL'
  collapsedGroups.value.clear()
  if (role) applyRole(role)
}

function startCreate() {
  createdRole.value = null
  creating.value = true
  compareRoleId.value = null
  selectedRoleId.value = null
  permissionKeyword.value = ''
  permissionFilterScope.value = 'ALL'
  selectedCategory.value = 'ALL'
  collapsedGroups.value.clear()
  Object.assign(roleForm, {
    roleCode: '',
    roleName: '',
    description: '',
    status: 'ACTIVE',
    permissionIds: [],
  })
}

function copyRoleAsCustom(sourceRole: PlatformRoleManagementView) {
  const selectable = new Set(props.permissions.filter(canAssignPermission).map(p => p.id))
  const assignableIds = sourceRole.permissionIds.filter(id => selectable.has(id))
  startCreate()
  Object.assign(roleForm, {
    roleCode: '',
    roleName: `${sourceRole.roleName} · 副本`,
    description: sourceRole.description || '',
    status: 'ACTIVE',
    permissionIds: assignableIds,
  })
}

function cancelCreate() {
  selectRole(props.roles[0] ?? null)
}

function copyCode(text: string) {
  if (!text) return
  if (navigator?.clipboard?.writeText) {
    navigator.clipboard
      .writeText(text)
      .then(() => {
        ElMessage.success('角色编码已复制')
      })
      .catch(() => {
        ElMessage.info(text)
      })
  } else {
    ElMessage.info(text)
  }
}

async function saveRole() {
  if (saving.value || isReadOnly.value || props.loading) return
  const normalizedCode = normalizeRoleCode(roleForm.roleCode)
  if (!normalizedCode) return ElMessage.warning('请输入角色编码')
  if (creating.value && isReservedSystemRoleCode(normalizedCode)) {
    return ElMessage.warning(`${normalizedCode} 为系统预置保留角色编码，请使用其他自定义编码`)
  }
  if (!roleForm.roleName.trim()) return ElMessage.warning('请输入角色名称')
  if (roleForm.status === 'ACTIVE' && !roleForm.permissionIds.length) {
    return ElMessage.warning('启用角色至少需要包含一项权限')
  }

  let acknowledgeAssignedUsers = false
  if (
    !creating.value &&
    selectedRole.value &&
    roleForm.status === 'INACTIVE' &&
    selectedRole.value.grantCount > 0
  ) {
    const role = selectedRole.value
    try {
      await ElMessageBox.confirm(
        `该角色的 ${role.grantCount} 条授权涉及 ${role.userCount} 个账号。停用期间现有授权均不生效，是否确认？`,
        '确认停用角色',
        { type: 'warning', confirmButtonText: '确认停用' },
      )
    } catch {
      return
    }
    if (selectedRole.value !== role || roleForm.status !== 'INACTIVE' || creating.value || props.loading || saving.value) return
    acknowledgeAssignedUsers = true
  }

  saving.value = true
  try {
    if (creating.value) {
      const { data } = await createPlatformRole({
        roleCode: normalizedCode,
        roleName: roleForm.roleName.trim(),
        description: roleForm.description.trim() || undefined,
        status: roleForm.status,
        permissionIds: roleForm.permissionIds,
      })
      createdRole.value = data
      selectedRoleId.value = data.id
      creating.value = false
      ElMessage.success('自定义角色已成功创建')
    } else if (selectedRole.value) {
      await updatePlatformRole(selectedRole.value.id, {
        roleName: roleForm.roleName.trim(),
        description: roleForm.description.trim() || undefined,
        status: roleForm.status,
        permissionIds: roleForm.permissionIds,
        acknowledgeAssignedUsers,
      })
      ElMessage.success('角色权限配置已保存')
    }
    emit('changed')
  } finally {
    saving.value = false
  }
}

function selectedCount(permissions: readonly PlatformPermissionView[]) {
  const selected = new Set(roleForm.permissionIds)
  return permissions.filter((permission) => selected.has(permission.id)).length
}
</script>

<style scoped lang="scss">
.role-workbench {
  display: grid;
  min-width: 0;
  min-height: 0;
  grid-template-columns: 268px minmax(0, 1fr);
  gap: var(--layout-section-gap);
}

.role-directory,
.role-detail {
  display: flex;
  min-width: 0;
  min-height: 0;
  flex-direction: column;
  padding: var(--layout-panel-padding);
}

.role-directory {
  gap: 10px;
  overflow: hidden;
}

.role-directory__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.header-title {
  display: flex;
  align-items: center;
  gap: 6px;
  white-space: nowrap;

  strong {
    font-size: 14px;
    font-weight: 650;
  }
}

.role-count-badge {
  color: var(--text-secondary);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}

.create-role-btn {
  flex-shrink: 0;
}

.role-search-wrap {
  width: 100%;
}

.role-kind-filter {
  flex-shrink: 0;
  :deep(.liquid-glass-nav__items) { flex-wrap: nowrap; }
  :deep(.liquid-glass-nav__items > button) { flex: 1; gap: 4px; padding-inline: 3px; white-space: nowrap; }

  span {
    color: var(--text-muted);
    font-size: 11px;
    font-variant-numeric: tabular-nums;
  }
}

.role-list {
  display: flex;
  flex: 1;
  min-height: 0;
  flex-direction: column;
  gap: 4px;
  overflow-y: auto;
}

.role-directory__hint {
  margin: 0;
  padding-top: 10px;
  border-top: 1px solid var(--border-divider);
  color: var(--text-secondary);
  font-size: 11px;
  line-height: 1.5;
}

.role-item {
  position: relative;
  display: flex;
  width: 100%;
  flex-shrink: 0;
  align-items: center;
  gap: 9px;
  padding: 9px 10px;
  border: 1px solid transparent;
  border-radius: var(--radius-md);
  color: var(--text-primary);
  background: transparent;
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition:
    background var(--motion-duration-fast) ease,
    border-color var(--motion-duration-fast) ease;
}

.role-item:hover {
  background: var(--surface-hover);
}

.role-item.is-active {
  border-color: var(--border-focus);
  background: var(--surface-glass-selected);
}

.role-item.is-active::before {
  position: absolute;
  top: 11px;
  bottom: 11px;
  left: 0;
  width: 3px;
  border-radius: 0 2px 2px 0;
  background: var(--brand-on-surface);
  content: '';
}

.role-item__icon {
  display: grid;
  width: 28px;
  height: 28px;
  flex-shrink: 0;
  place-items: center;
  border-radius: var(--radius-sm);
  color: var(--brand-on-surface);
  background: var(--surface-glass-inset);
  font-size: 14px;
}

.role-item__icon.system {
  color: var(--status-warning);
}

.role-item__body {
  display: flex;
  min-width: 0;
  flex: 1;
  flex-direction: column;
  gap: 2px;
}

.role-item__title-row {
  display: flex;
  min-width: 0;
}

.role-item__name {
  overflow: hidden;
  font-size: 13px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.role-item__code {
  overflow: hidden;
  color: var(--text-secondary);
  font-family: var(--font-family-mono);
  font-size: 10px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.role-item__tags {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  gap: 4px;
}

.type-tag {
  height: 20px;
  padding: 0 4px;
  font-size: 10px;
}

.inactive-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--text-muted);
}

.role-detail {
  gap: 12px;
  overflow-y: auto;
}

.role-detail__header {
  display: flex;
  flex-shrink: 0;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px 18px;
  flex-wrap: wrap;
}

.header-main {
  display: flex;
  min-width: 0;
  flex: 1 1 340px;
  flex-direction: column;
  gap: 6px;
}

.header-side {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-end;
  gap: 10px 16px;
}

.header-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.compare-role-select {
  width: 172px;
}

.title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.role-title {
  margin: 0;
  color: var(--text-primary);
  font-size: 20px;
  font-weight: 650;
  line-height: 1.4;
  overflow-wrap: anywhere;
}

.role-subtitle {
  margin: 0;
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 1.6;
}

.role-stats-capsules {
  display: flex;
  align-items: center;
  gap: 14px;
}

.stat-capsule {
  display: flex;
  align-items: baseline;
  gap: 5px;
  white-space: nowrap;
}

.capsule-label {
  color: var(--text-secondary);
  font-size: 11px;
}

.capsule-value {
  color: var(--text-primary);
  font-size: 14px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.role-meta-summary {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  gap: 6px 22px;
  flex-wrap: wrap;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--border-divider);
}

.meta-item {
  display: flex;
  min-width: 0;
  align-items: center;
  gap: 8px;
}

.meta-label {
  color: var(--text-secondary);
  font-size: 11px;
  white-space: nowrap;
}

.meta-value-code {
  display: flex;
  min-width: 0;
  align-items: center;
  gap: 6px;

  code {
    padding: 0;
    color: var(--text-secondary);
    background: transparent;
    font-family: var(--font-family-mono);
    font-size: 11px;
    overflow-wrap: anywhere;
  }
}

.meta-badge-text {
  color: var(--text-secondary);
  font-size: 11px;
}

.notice-bar {
  flex-shrink: 0;
}

.role-form {
  flex-shrink: 0;
}

.role-form__grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0 16px;
}

.role-form :deep(.el-form-item) {
  margin-bottom: 10px;
}

.role-form :deep(.el-form-item__label) {
  margin-bottom: 5px;
  font-size: 12px;
}

.role-form :deep(.liquid-glass-input) {
  width: 100%;
}

.permission-section {
  display: flex;
  min-height: 180px;
  flex: 1;
  flex-direction: column;
  gap: 10px;
}

.permission-heading {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: space-between;
  gap: 8px 12px;
  flex-wrap: wrap;
}

.permission-title-wrap {
  display: flex;
  align-items: center;
  gap: 10px 14px;
  flex-wrap: wrap;

  h3 {
    margin: 0;
    font-size: 14px;
    font-weight: 650;
  }
}

.heading-controls {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.selected-summary {
  color: var(--text-secondary);
  font-size: 12px;
  white-space: nowrap;

  em {
    color: var(--brand-on-surface);
    font-style: normal;
    font-weight: 650;
  }
}

.matrix-legend {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  color: var(--text-secondary);
  font-size: 11px;
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  white-space: nowrap;
}

.legend-dot {
  width: 8px;
  height: 8px;
  border-radius: 2px;

  &.is-granted {
    background: var(--brand-primary);
  }

  &.is-risky {
    background: var(--status-warning);
  }

  &.is-system {
    background: var(--status-neutral);
  }
}

.category-filter-bar {
  display: flex;
  flex-shrink: 0;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.category-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-pill);
  color: var(--text-secondary);
  background: var(--surface-glass-inset);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
  transition:
    background var(--motion-duration-fast) ease,
    border-color var(--motion-duration-fast) ease,
    color var(--motion-duration-fast) ease;

  small {
    color: var(--text-muted);
    font-size: 10px;
    font-variant-numeric: tabular-nums;
  }

  &:hover {
    background: var(--surface-hover);
    color: var(--text-primary);
  }

  &.is-active {
    border-color: var(--border-focus);
    background: var(--surface-glass-selected);
    color: var(--text-primary);
    font-weight: 600;

    small {
      color: var(--brand-on-surface);
    }
  }
}

.permission-toolbar {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: space-between;
  gap: 8px 12px;
  flex-wrap: wrap;
}

.scope-switch,
.view-mode-switch {
  flex-shrink: 0;

  span {
    color: var(--text-muted);
    font-size: 11px;
    font-variant-numeric: tabular-nums;
  }
}

.permission-search-input {
  width: 280px;
  min-width: 210px;
  flex: 0 1 280px;
}

.quick-actions {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;

  > span {
    color: var(--text-secondary);
    font-size: 11px;
  }
}

.permission-scroll-area {
  min-height: 0;
  flex: 1;
  overflow-y: auto;
  overscroll-behavior: contain;
  scrollbar-gutter: stable;
}

.matrix-container {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.matrix-table-shell {
  overflow-x: auto;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
}

.permission-matrix-table {
  width: 100%;
  border-collapse: separate;
  border-spacing: 0;
  font-size: 12px;

  th,
  td {
    padding: 8px 10px;
    border-bottom: 1px solid var(--border-divider);
  }

  thead th {
    position: sticky;
    top: 0;
    z-index: 1;
    background: var(--surface-reading-sticky);
    color: var(--text-secondary);
    font-weight: 600;
    text-align: center;
    white-space: nowrap;
  }

  thead th.module-col {
    min-width: 156px;
    text-align: left;
  }

  thead th.is-risky-col {
    color: var(--status-warning);
  }

  tbody tr:last-child td {
    border-bottom: 0;
  }
}

.matrix-category-band td {
  padding: 7px 12px;
  background: var(--surface-reading-header);
}

.category-band-inner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px 14px;
  flex-wrap: wrap;
}

.category-band-title {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;

  strong {
    color: var(--text-primary);
    font-size: 12px;
    font-weight: 650;
  }
}

.category-band-desc {
  color: var(--text-muted);
  font-size: 11px;
}

.category-band-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.category-toggle-btn {
  font-size: 11px;
}

.matrix-module-row:hover td {
  background: var(--surface-hover);
}

.module-cell {
  text-align: left;
}

.module-bulk-btn,
.module-readonly-title {
  display: inline-flex;
  width: 100%;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;

  strong {
    font-size: 12px;
    font-weight: 600;
  }

  small {
    color: var(--text-muted);
    font-size: 10px;
    font-variant-numeric: tabular-nums;
  }
}

.module-bulk-btn {
  padding: 0;
  border: 0;
  color: var(--brand-on-surface);
  background: transparent;
  font: inherit;
  text-align: left;
  cursor: pointer;

  &:hover strong {
    text-decoration: underline;
    text-underline-offset: 3px;
  }
}

.matrix-action-cell {
  width: 88px;
  text-align: center;
  vertical-align: middle;
}

.matrix-cell-control {
  display: inline-grid;
  place-items: center;
}

.matrix-na {
  color: var(--text-disabled);
  user-select: none;
}

.matrix-tick,
.matrix-box {
  display: inline-grid;
  width: 17px;
  height: 17px;
  flex-shrink: 0;
  place-items: center;
  border-radius: 5px;
  font-size: 11px;
}

.matrix-box {
  border: 1px solid var(--border-readable);
  background: transparent;
}

.matrix-tick {
  color: var(--text-on-brand);
  background: var(--brand-primary);

  &.is-warning {
    background: var(--status-warning);
  }
}

.special-permissions-block {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.special-block-header {
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;

  h4 {
    margin: 0;
    color: var(--text-primary);
    font-size: 13px;
    font-weight: 650;
  }

  span {
    color: var(--text-secondary);
    font-size: 11px;
  }
}

.special-category-group {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
}

.special-category-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;

  strong {
    color: var(--text-secondary);
    font-size: 11px;
    font-weight: 600;
  }
}

.special-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(260px, 1fr));
  gap: 8px;
}

.special-item {
  display: flex;
  min-height: auto;
  flex-direction: column;
  align-items: stretch;
  justify-content: space-between;
  gap: 6px;
  padding: 8px 10px;
  border: 1px solid var(--border-divider);
  border-radius: var(--radius-sm);
  background: var(--surface-glass-control);
}

.special-item__main {
  display: flex;
  min-width: 0;
  align-items: center;
  gap: 8px;
}

.special-item__meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.special-item__badges {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.risk-tag {
  display: inline-flex;
  flex-shrink: 0;
  align-items: center;
  padding: 1px 6px;
  border-radius: var(--radius-pill);
  color: var(--status-warning);
  background: var(--status-warning-soft);
  font-size: 10px;
  font-weight: 600;
  white-space: nowrap;
}

/* 对比表 */
.compare-table {
  width: 100%;
  border-collapse: separate;
  border-spacing: 0;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  font-size: 12px;

  th,
  td {
    padding: 9px 12px;
    border-bottom: 1px solid var(--border-divider);
    text-align: left;
  }

  thead th {
    position: sticky;
    top: 0;
    background: var(--surface-reading-sticky);
    color: var(--text-secondary);
    font-weight: 600;
  }

  tbody tr:last-child td {
    border-bottom: 0;
  }

  tbody tr.is-diff td {
    background: var(--surface-reading-stripe);
  }
}

.compare-domain-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;

  small {
    color: var(--text-muted);
    font-size: 11px;
  }
}

.compare-cat {
  font-weight: 600;
}

.compare-perm-cell {
  code {
    color: var(--text-secondary);
    font-family: var(--font-family-mono);
    font-size: 11px;
  }
}

.compare-perm-title {
  display: flex;
  align-items: center;
  gap: 6px;
}

.compare-state {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: var(--radius-pill);
  color: var(--text-muted);
  background: var(--status-neutral-soft);
  font-size: 11px;
  white-space: nowrap;

  &.is-granted {
    color: var(--status-success);
    background: var(--status-success-soft);
    font-weight: 600;
  }

  &.is-risky {
    color: var(--status-warning);
    background: var(--status-warning-soft);
  }
}

/* 分类明细列表 */
.permission-group + .permission-group {
  margin-top: 6px;
}

.group-header {
  display: flex;
  min-width: 0;
  align-items: center;
  gap: 10px;
  padding: 0 10px;
  border-radius: var(--radius-sm);
  background: var(--surface-glass-inset);
}

.group-disclosure {
  display: flex;
  min-width: 0;
  min-height: 34px;
  flex: 1;
  align-items: center;
  gap: 8px;
  padding: 5px 0;
  border: 0;
  color: var(--text-primary);
  background: transparent;
  font: inherit;
  text-align: left;
  cursor: pointer;
}

.group-chevron {
  flex-shrink: 0;
  color: var(--text-muted);
  font-size: 11px;
  transition: transform var(--motion-duration-fast) ease;

  &.is-collapsed {
    transform: rotate(-90deg);
  }
}

.group-category-tag {
  flex-shrink: 0;
  padding: 1px 6px;
  border-radius: var(--radius-sm);
  color: var(--brand-on-surface);
  background: var(--surface-glass-selected);
  font-size: 10px;
  font-weight: 600;
}

.group-name {
  font-size: 12px;
  font-weight: 600;
  overflow-wrap: anywhere;
}

.group-disclosure .group-code {
  overflow: hidden;
  max-width: 30%;
  padding: 0;
  color: var(--text-muted);
  background: transparent;
  font-family: var(--font-family-mono);
  font-size: 10px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.group-badge {
  margin-left: auto;
  color: var(--text-secondary);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.text-action {
  flex-shrink: 0;
  padding: 4px 0;
  border: 0;
  color: var(--text-secondary);
  background: transparent;
  font: inherit;
  font-size: 12px;
  cursor: pointer;

  &:hover {
    color: var(--brand-on-surface);
  }
}

.group-toggle-btn {
  font-size: 11px;
}

.permission-groups .permission-row {
  display: grid;
  min-height: 40px;
  grid-template-columns: minmax(0, 1.15fr) minmax(0, 1fr) 72px;
  align-items: center;
  gap: 8px 16px;
  padding: 8px 10px;
  border-bottom: 1px solid var(--border-divider);
}

.permission-groups .permission-row:last-child {
  border-bottom: 0;
}

.permission-row:not(.is-readonly):hover {
  background: var(--surface-hover);
}

.permission-identity {
  min-width: 0;
}

.permission-label {
  display: flex;
  min-width: 0;
  align-items: center;
  gap: 8px;
}

.permission-indicator {
  flex-shrink: 0;
  color: var(--text-muted);
  font-size: 14px;

  &.is-included {
    color: var(--status-success);
  }
}

.permission-name {
  color: var(--text-primary);
  font-size: 12px;
  font-weight: 500;
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.permission-label :deep(.el-checkbox),
.special-item__main :deep(.el-checkbox) {
  height: auto;
  min-height: 22px;
  margin: 0;
  white-space: normal;
}

.permission-label :deep(.el-checkbox__label),
.special-item__main :deep(.el-checkbox__label) {
  min-width: 0;
  padding-left: 8px;
  white-space: normal;
}

.permission-label :deep(.el-checkbox.is-disabled .permission-name),
.special-item__main :deep(.el-checkbox.is-disabled .permission-name) {
  color: var(--text-muted);
}

.permission-code {
  min-width: 0;
  padding: 0;
  color: var(--text-secondary);
  background: transparent;
  font-family: var(--font-family-mono);
  font-size: 11px;
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.permission-status {
  display: inline-flex;
  align-items: center;
  justify-content: flex-end;
  gap: 4px;
  color: var(--text-muted);
  font-size: 11px;
  white-space: nowrap;

  &.is-included {
    color: var(--status-success);
  }
}

.permission-desc {
  margin: 3px 0 0 22px;
  color: var(--text-secondary);
  font-size: 11px;
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.role-actions {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-top: 12px;
  border-top: 1px solid var(--border-divider);
}

.role-actions__hint {
  color: var(--text-secondary);
  font-size: 11px;
  line-height: 1.6;
}

.role-actions__buttons {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  gap: 8px;
}

.role-item:focus-visible,
.group-disclosure:focus-visible,
.text-action:focus-visible,
.category-pill:focus-visible,
.module-bulk-btn:focus-visible {
  outline: 2px solid var(--border-focus);
  outline-offset: 2px;
}

@media (max-width: 1080px), (max-height: 740px) {
  .role-workbench {
    align-items: start;
  }

  .role-detail,
  .permission-scroll-area {
    overflow: visible;
  }
}

@media (max-width: 1080px) {
  .role-workbench {
    grid-template-columns: 1fr;
  }

  .role-list {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    max-height: 220px;
  }

  .role-directory__hint {
    padding-top: 8px;
  }
}

@media (max-width: 760px) {
  .role-workbench {
    gap: 12px;
  }

  .role-list {
    grid-template-columns: 1fr;
    max-height: 200px;
  }

  .role-form__grid {
    grid-template-columns: 1fr;
  }

  .role-detail__header,
  .role-actions {
    flex-direction: column;
    align-items: stretch;
  }

  .header-main {
    flex-basis: auto;
  }

  .header-side {
    justify-content: flex-start;
  }

  .role-title {
    font-size: 18px;
  }

  .permission-toolbar {
    align-items: stretch;
  }

  .permission-search-input {
    width: 100%;
    min-width: 0;
    flex: 1 1 100%;
  }

  .permission-groups .permission-row {
    grid-template-columns: minmax(0, 1fr) auto;
    gap: 3px 8px;
  }

  .permission-identity {
    grid-column: 1;
    grid-row: 1;
  }

  .permission-groups .permission-row .permission-code {
    grid-column: 1;
    grid-row: 2;
    padding-left: 22px;
    font-size: 10px;
  }

  .permission-groups .permission-status {
    grid-column: 2;
    grid-row: 1 / 3;
  }

  .group-disclosure .group-code {
    display: none;
  }
}

@media (prefers-reduced-motion: reduce) {
  .role-item,
  .group-chevron,
  .category-pill {
    transition: none;
  }
}

@media (forced-colors: active) {
  .role-item.is-active,
  .category-pill.is-active {
    outline: 1px solid Highlight;
  }

  .matrix-tick {
    border: 1px solid ButtonText;
  }

  .permission-indicator.is-included,
  .permission-status.is-included {
    color: CanvasText;
  }
}
</style>
