package com.enterprise.ai.control.memory;

import java.util.regex.Pattern;

/** Only a verbatim, single directive can bypass an owner review. No model-provided consent flag. */
public final class PersonalMemoryIntent {
    private PersonalMemoryIntent() {}
    private static final Pattern STOP = Pattern.compile(
            "(?iu)^(?:请)?(?:以后|今后|从现在起)?(?:不要|别|停止)(?:再|自动)?(?:记住|记录|保存)(?:我说的|我的)?(?:任何内容|任何东西|内容|记忆|个人记忆)?[。！!]?$|^stop (?:saving|remembering) (?:my )?(?:memories|anything)[.!]?$");
    private static final Pattern SAVE = Pattern.compile(
            "(?iu)^(?:请|麻烦你?)?(?:帮我|给我)?(?:记住|记下|记一下|保存到记忆|remember\\b)(?:一下)?[，,：:\\s]*(.+)$");
    private static final Pattern QUOTE = Pattern.compile("[“”\"‘’「」]");
    private static final Pattern UNSAFE = Pattern.compile(
            "(?iu)不要记|不用记|不能记|请勿记|别记|不要保存|别保存|不要删|不要改|不许|不要忘|don't |do not |[?？\\r\\n]|^(?:假设|如果|例如|翻译|转述|引用|总结|解释|示例|示范|他说|她说)");
    public static boolean stop(String text) {
        return text != null && STOP.matcher(text.trim()).matches();
    }
    public static boolean explicit(String operation, String text) {
        if (text == null || text.isBlank() || text.length() > 16_000) return false;
        String s = text.trim();
        if (stop(s) || QUOTE.matcher(s).find() || UNSAFE.matcher(s).find()) return false;
        return switch (operation) {
            case "SAVE" -> SAVE.matcher(s).matches() || s.matches("(?iu).*(?:顺便|并且|同时)(?:帮我)?记(?:住|下).+")
                    || s.matches("(?iu)^(以后|今后|从现在开始|from now on).*(?:默认|回复|回答|习惯|偏好|always|reply|respond).*");
            case "UPDATE" -> s.matches("(?iu)^(?:请|帮我|请帮我)?(?:把|将|更新|修改|更正|以后|change |update |replace ).*(?:改|换|更新|更正|记忆|偏好|默认|memory|preference).*");
            case "FORGET" -> s.matches("(?iu)^(?:请|帮我|请帮我)?(?:忘记|忘掉|删除|清除|删掉|forget |remove |delete ).+");
            default -> false;
        };
    }
    /** Explain a rejected direct request without quoting the user's text or treating a quotation as consent. */
    public static String rejectionMessage(String operation, String text) {
        if ("SAVE".equals(operation) && text != null && text.length() <= 16_000) {
            String s = text.trim();
            if (SAVE.matcher(s).matches() && QUOTE.matcher(s).find() && !UNSAFE.matcher(s).find()) {
                return "这条记忆未保存。内容含引号，无法确认是否是你本人的要求。请用自己的话单独发送一条不带引号的记忆要求。"
                        + "如需保留引号，可在员工个人页的「我的记忆」中手动添加。";
            }
        }
        return "请本人明确提出要记住、更正或忘掉的内容";
    }
    public static boolean verbatim(String text, String content) {
        if (text == null || content == null) return false;
        var match = SAVE.matcher(text.trim());
        return match.matches() && match.group(1).replaceFirst("[。.!！]+$", "").trim()
                .equals(content.trim().replaceFirst("[。.!！]+$", ""))
                && !content.matches(".*(?:[；;。]|顺便|并且|同时|以及|另一个).*");
    }
    public static boolean exactReplacement(String message, String previous, String next) {
        return message != null && previous != null && next != null && !next.isBlank()
                && message.trim().matches("^(?:请|帮我|请帮我)?(?:把|将)(?:记忆)?[：: ]*"
                        + Pattern.quote(previous) + "(?:改为|改成|换成|更新为)" + Pattern.quote(next) + "[。！]?$");
    }
    /** Only recognized presentation preferences have a platform-defined singleton key. */
    public static String preferenceKey(String type, String content) {
        if (!("PREFERENCE".equals(type) || "RULE".equals(type)) || content == null) return null;
        String text = content.trim().replaceFirst("[。.!！]+$", "");
        if (text.matches("(?iu)(?:以后|今后)?(?:请|都|默认|尽量)*(?:用|使用)(?:简体中文|繁体中文|中文|英文|英语|日语|法语)(?:回答|回复|交流)(?:我)?|(?:always )?(?:reply|respond) in (?:english|chinese)"))
            return "response-language";
        if (text.matches("(?:以后|今后)?(?:回答|回复)(?:请|尽量|更|要)*(?:简短|简洁|详细|精简|详细一些|详细一点|简短一点)"))
            return "response-detail";
        return null;
    }
}
