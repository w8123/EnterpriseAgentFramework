package com.enterprise.ai.agent.capability.catalog.scan;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("capability_scan_project")
public class ScanProjectEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;

    /** 稳定项目编码；SDK 注册和跨系统引用优先使用，旧扫描项目为空时可由 name 归一化生成。 */
    private String projectCode;

    /** 项目形态：SCAN / REGISTERED / HYBRID。 */
    private String projectKind;

    /** SDK 首次注册状态，历史或非 SDK 项目可以为空。 */
    private String sdkRegistrationStatus;

    private String sdkLanguage;

    /** Null until the first SDK registration, heartbeat or source inventory fixes the project mode. */
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private Boolean sdkPartitioned;

    /** 环境：dev / test / prod / default。 */
    private String environment;

    public static String normalizeEnvironment(String raw) {
        return raw == null || raw.isBlank() ? "default" : raw.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /** 项目负责人或团队标识。 */
    private String owner;

    /** 可见性：PRIVATE / PROJECT / SHARED / PUBLIC。 */
    private String visibility;

    private String baseUrl;

    /** 浏览器访问业务系统的页面地址，与后端调用地址分开。 */
    private String businessPageUrl;

    private String contextPath;

    /** 业务系统项目背景说明（纯文本或 Markdown，不含凭据），供内部 Agent 理解系统领域上下文。 */
    // Only explicit background edits may update this field. SDK heartbeats and scans can hold stale entities.
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private String projectBackground;

    /** 上传的 OpenAPI 文档文件名，仅作来源标签。 */
    private String specFile;

    /** 上传的 OpenAPI 文档内容；体积较大，列表查询不加载，扫描时单独读取。 */
    @TableField(select = false)
    private String openapiDocument;

    /** 上传文档内容的 SHA-256，参与扫描修订判断。 */
    private String openapiDocumentSha256;

    private String status;

    private String errorMessage;

    /** 上次成功完成扫描时间，作增量基线 */
    private LocalDateTime lastScannedAt;

    /** AI Coding tools use this project key to fetch the onboarding manifest without platform login. */
    private String aiCodingAccessKey;

    /** True when AI Coding manifest access is enabled for this project. */
    private Boolean aiCodingAccessEnabled;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
