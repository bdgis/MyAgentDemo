package com.agentplatform.common;

/**
 * 业务错误码。
 *
 * <p>设计原则：错误码是给前端做分支和给用户看文案用的，所以是语义化字符串而不是数字，
 * 前端可以据 {@link #retryable()} 决定「重试」还是「改输入」。
 */
public enum BizErrorCode {

    /** 请求头 X-User-Id 缺失 */
    USER_NOT_SPECIFIED("必须指明当前用户（请求头 X-User-Id）", false),

    /** X-User-Id 在 ai_user 表里不存在 */
    USER_NOT_FOUND("当前用户不存在或已停用", false),

    /** 会话不存在，或不属于当前用户 */
    SESSION_NOT_FOUND("会话不存在，或不属于当前用户", false),

    /** 会话上有待确认的风险操作没处理，就先发了新消息 */
    PENDING_CONFIRMATION_REQUIRED("上一轮有风险操作等待你确认，请先处理", true),

    /** 恢复执行时找不到对应的待确认工具调用 */
    CONFIRMATION_NOT_MATCHED("要确认的操作已失效，请重新发起", true),

    /** skill 名称已被占用（框架层面 name 全局唯一） */
    SKILL_NAME_CONFLICT("技能名称已被占用，请改名后再上传", false),

    /** skill 不在当前用户的可管理范围内 */
    SKILL_NOT_EDITABLE("没有权限修改或删除该技能", false),

    /** skill 不存在，或对当前用户不可见 */
    SKILL_NOT_FOUND("技能不存在，或对你不可见", false),

    /** 建技能的文件不是 .md / .zip，或解析不出 name/description */
    SKILL_FORMAT_UNSUPPORTED("技能文件需要 .md 或 .zip，且 SKILL.md 顶部要有 name / description", false),

    /** skill 名称含非法字符（服务端与 DTO 用同一条正则） */
    SKILL_NAME_INVALID(
            "技能名称只能用中文、字母、数字、下划线、连字符，长度 1-64", false),

    /** 入参不合法（如选 GROUP 却没选小组） */
    INVALID_REQUEST("请求参数不合法", false),

    /** 附件超出大小限制 */
    ATTACHMENT_TOO_LARGE("文件超过 20MB 上限", false),

    /** 一条消息附带的附件数量超过上限 */
    ATTACHMENT_COUNT_EXCEEDED("一条消息附带的附件数量超过上限", false),

    /** 多个附件抽取出的文本总量超过单条消息上限（超限直接报错，不做静默截断） */
    ATTACHMENT_TOTAL_TOO_LARGE("这几个附件的内容加起来超过单条消息上限，请分开发送", false),

    /** 附件格式不支持解析 */
    ATTACHMENT_FORMAT_UNSUPPORTED("暂不支持该文件格式的内容抽取", false),

    /** 附件不存在，或不属于当前会话 */
    ATTACHMENT_NOT_FOUND("附件不存在，或不属于当前会话", false),

    /** 请求的路径本身不存在（打错的接口名、缺失的静态资源），不是服务故障 */
    RESOURCE_NOT_FOUND("请求的地址不存在", false),

    /** 模型或框架抛出的未预期异常 */
    INTERNAL_ERROR("服务内部异常，请稍后重试", true);

    private final String defaultMessage;
    private final boolean retryable;

    BizErrorCode(String defaultMessage, boolean retryable) {
        this.defaultMessage = defaultMessage;
        this.retryable = retryable;
    }

    public String code() {
        return name();
    }

    public String defaultMessage() {
        return defaultMessage;
    }

    /** 前端据此决定展示「重试」按钮还是让用户修改输入 */
    public boolean retryable() {
        return retryable;
    }
}
