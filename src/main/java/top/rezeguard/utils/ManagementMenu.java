package top.rezeguard.utils;

import org.springframework.web.util.HtmlUtils;

/** Shared presentation only; permission checks stay at the callback boundary. */
public final class ManagementMenu {
    private ManagementMenu() { }

    public static String header(String title, String groupName, String groupId) {
        return "<b>" + escape(title) + " · " + escape(groupName == null ? groupId : groupName)
                + "</b>\n群组 ID：<code>" + escape(groupId) + "</code>\n";
    }

    public static String flag(String value) {
        return "open".equals(value) ? "已开启" : "已关闭";
    }

    public static String escape(String value) {
        return HtmlUtils.htmlEscape(value == null ? "" : value);
    }
}
