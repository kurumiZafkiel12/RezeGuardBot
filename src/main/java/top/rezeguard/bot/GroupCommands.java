package top.rezeguard.bot;

import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.methods.commands.SetMyCommands;
import org.telegram.telegrambots.meta.api.objects.commands.BotCommand;
import org.telegram.telegrambots.meta.api.objects.commands.scope.BotCommandScopeAllChatAdministrators;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;

import java.util.Arrays;
import java.util.List;

@Component
public class GroupCommands {
    public void setGroupCommands(AbsSender sender) throws TelegramApiException {
        List<BotCommand> commands = Arrays.asList(
                new BotCommand("/setbot", "设置机器人，仅群主可用"),
                new BotCommand("/report", "回复消息举报给管理员"),
                new BotCommand("/warn", "回复成员消息记一次警告（管理员）"),
                new BotCommand("/unwarn", "回复成员消息撤销一次警告（管理员）"),
                new BotCommand("/warns", "查看成员有效警告记录"),
                new BotCommand("/purge", "回复起点消息批量清屏（管理员）"),
                new BotCommand("/trust", "将成员加入本群信任白名单（管理员）"),
                new BotCommand("/untrust", "将成员移出本群信任白名单（管理员）"),
                new BotCommand("/trustlist", "查看本群信任白名单（管理员）"),
                new BotCommand("/testverify", "在私聊预览验证方式"),
                new BotCommand("/rank", "生成词云排行榜"),
                new BotCommand("/ban", "!或/ban user 时间(可选) 原因(可选)"),
                new BotCommand("/dban","可Ban掉用户的同时，删除他的发言，格式参考Ban"),
                new BotCommand("/unban", "解封用户，!或/unban user"),
                new BotCommand("/mute", "禁言用户，格式参考Ban"),
                new BotCommand("/unmute","解除用户发言限制，!或/unmute user")
        );

        BotCommandScopeAllChatAdministrators scope = new BotCommandScopeAllChatAdministrators();


        SetMyCommands setMyCommands = new SetMyCommands();
        setMyCommands.setScope(scope);
        setMyCommands.setCommands(commands);

        sender.execute(setMyCommands);
    }
}
