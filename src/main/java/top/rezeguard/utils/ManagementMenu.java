package top.rezeguard.utils;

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

    /** Escapes only characters defined by Telegram HTML parse mode so Unicode like '·' stays literal. */
    public static String escape(String value) {
        if (value == null) return "";
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
