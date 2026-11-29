package top.rezeguard.utils;

import org.quartz.CronExpression;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

@Component
public class ReplyLegal {

    private static final Pattern MULTI_NEWLINE = Pattern.compile("\\R{2,}");

    private boolean seconds(String value) {
        try { return value.matches("[0-9]+") && Integer.parseInt(value) >= 0; }
        catch (NumberFormatException e) { return false; }
    }

    public boolean validateRule(String input) {
        if (input == null || input.contains(" | ") || MULTI_NEWLINE.matcher(input).find()) return false;
        String[] mainParts = input.split("===", -1);
        if (mainParts.length != 2 || mainParts[0].trim().isEmpty()) return false;

        try {
            Pattern.compile(mainParts[0]);
        } catch (PatternSyntaxException e) {
            return false;
        }

        String[] conditions = mainParts[1].split("&&", -1);
        if (conditions.length < 1 || conditions.length > 4) return false;

        // 验证消息部分
        if (conditions[0].isEmpty()) return false;

        for (String condition : conditions) if (condition.isEmpty()) return false;
        // KeywordsFormat consumes EVERY segment, including the reply text.
        // Keep that legacy meaning, but validate reserved prefixes before any write.
        for (int i = 0; i < conditions.length; i++) {
            String condition = conditions[i];
            if (condition.startsWith("del=")) {
                if (!condition.matches("del=x=[0-9]+、y=[0-9]+")) return false;
                String[] times = condition.substring(6).split("、y=", -1);
                if (!seconds(times[0]) || !seconds(times[1])) return false;
            }
            if (condition.startsWith("crontab=")) {
                try { new CronExpression(conditions[0]); }
                catch (Exception e) { return false; }
                String[] time = condition.substring(8).split("、", -1);
                if (time.length < 3 || time.length > 4
                        || !Arrays.asList("onlysendmessage", "sendwordcloud", "allowmedia", "forbidmedia")
                            .contains(time[0].toLowerCase(java.util.Locale.ROOT))
                        || time[1].trim().isEmpty() || !seconds(time[2])) return false;
            }
            if (condition.startsWith("welcome=") && !seconds(condition.substring(8))) return false;
            if (condition.startsWith("intoGroupBan=") && !seconds(condition.substring(13))) return false;
        }
        boolean hasBtns = false, hasPhoto = false, hasVideo = false;

        for (int i = 0; i < conditions.length; i++) {
            if (conditions[i].startsWith("btns=")) {
                hasBtns = true;
                String[] buttonsLines = conditions[i].substring(5).split("\\$\\$\\$", -1);
                for (String buttonLine : buttonsLines) {
                    String[] buttons = buttonLine.split("%%", -1);
                    for (String button : buttons) {
                        String[] buttonParts = button.split(button.contains("$$") ? "\\$\\$" : "##", -1);
                        if (buttonParts.length != 2) return false;
                        if (buttonParts[0].trim().isEmpty() || buttonParts[1].trim().isEmpty()) return false;
                    }
                }
            } else if (conditions[i].startsWith("photo=")) {
                hasPhoto = true;
                String photoLink = conditions[i].substring(6);
                if (!photoLink.startsWith("https://") || photoLink.trim().length() <= "https://".length()) return false; // 检查链接有效性
            } else if (conditions[i].startsWith("video=")) {
                hasVideo = true;
                String videoLink = conditions[i].substring(6);
                if (!videoLink.startsWith("https://") || videoLink.trim().length() <= "https://".length()) return false; // 检查链接有效性
            }
        }

        if (hasPhoto && hasVideo) return false;  // 如果同时存在photo和video，则返回false

        // 验证机器人操作部分
        if ((conditions.length == 2 && !hasBtns && !hasPhoto && !hasVideo) || conditions.length == 3 || conditions.length == 4) {
            String botAction = conditions[conditions.length - 1];
            String[] botActionParts = botAction.split("=");

            if (botActionParts.length == 1) return false;
            // 确保操作有效
            String operation = botActionParts[0];
            if (!Arrays.asList("del", "kick", "ban", "intoGroupBan", "crontab", "welcome").contains(operation))
                return false;

            // 如果只有操作和字符串（针对部分群组设置）
            if ((operation.equals("welcome") || operation.equals("intoGroupBan") || operation.equals("crontab")) && botActionParts.length == 2) {
                if (operation.equals("crontab")) {
                    try {
                        new CronExpression(conditions[0]);
                    } catch (Exception e) {
                        return false;
                    }
                    String[] timeLegal = botActionParts[1].split("、");
                    return timeLegal.length >= 3 && timeLegal.length <= 4
                            && Arrays.asList("onlysendmessage", "sendwordcloud", "allowmedia", "forbidmedia")
                                .contains(timeLegal[0].toLowerCase(java.util.Locale.ROOT))
                            && !timeLegal[1].trim().isEmpty() && seconds(timeLegal[2]);
                }
                return true;
            } else if (botActionParts.length == 2) {
                return false;
            }

            // 如果有一个操作和x值的时间设置
            if (botActionParts.length == 3) {
                // 对时间设置部分进行进一步的分析
                if (!botActionParts[1].startsWith("x")) return false;

                try {
                    int x = Integer.parseInt(botActionParts[2]);
                } catch (NumberFormatException e) {
                    return false;
                }

                return true;  // 如果上述检查都通过，则返回true
            }

            // 如果有操作、x值和y值的时间设置
            if (botActionParts.length == 4) {
                // 对时间设置部分进行进一步的分析
                if (!botActionParts[1].startsWith("x")) return false;
                String[] timeParts = botActionParts[2].split("、");
                try {
                    int x = Integer.parseInt(timeParts[0]);
                } catch (NumberFormatException e) {
                    return false;
                }
                if (!botActionParts[2].contains("y")) return false;
                try {
                    int y = Integer.parseInt(botActionParts[3]);
                } catch (NumberFormatException e) {
                    return false;
                }

                return true;  // 如果上述检查都通过，则返回true
            }
        }

        return true;  // 其他情况，返回true
    }
}