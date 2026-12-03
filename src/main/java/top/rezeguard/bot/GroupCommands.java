package top.rezeguard.bot;

import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.methods.commands.SetMyCommands;
import org.telegram.telegrambots.meta.api.objects.commands.BotCommand;
import org.telegram.telegrambots.meta.api.objects.commands.scope.BotCommandScopeAllChatAdministrators;
import org.telegram.telegrambots.meta.api.objects.commands.scope.BotCommandScopeAllPrivateChats;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;

import java.util.Arrays;
import java.util.List;

@Component
public class GroupCommands {
    public void setGroupCommands(AbsSender sender) throws TelegramApiException {
        List<BotCommand> commands = Arrays.asList(
                new BotCommand("setbot", "设置机器人，仅群主可用"),
                new BotCommand("report", "回复消息举报给管理员"),
                new BotCommand("warn", "回复成员消息记一次警告（管理员）"),
                new BotCommand("unwarn", "回复成员消息撤销一次警告（管理员）"),
                new BotCommand("warns", "查看成员有效警告记录"),
                new BotCommand("purge", "回复起点消息批量清屏（管理员）"),
                new BotCommand("trust", "将成员加入本群信任白名单（管理员）"),
                new BotCommand("untrust", "将成员移出本群信任白名单（管理员）"),
                new BotCommand("trustlist", "查看本群信任白名单（管理员）"),
                new BotCommand("testverify", "在私聊预览验证方式"),
                new BotCommand("warnretry", "重试已达门槛的警告处罚（管理员）"),
                new BotCommand("ban", "!或/ban user 时间(可选) 原因(可选)"),
                new BotCommand("dban","可Ban掉用户的同时，删除他的发言，格式参考Ban"),
                new BotCommand("unban", "解封用户，!或/unban user"),
                new BotCommand("mute", "禁言用户，格式参考Ban"),
                new BotCommand("unmute","解除用户发言限制，!或/unmute user")
        );

        sender.execute(SetMyCommands.builder().scope(new BotCommandScopeAllChatAdministrators())
                .commands(commands).build());
        sender.execute(SetMyCommands.builder().scope(new BotCommandScopeAllPrivateChats()).commands(Arrays.asList(
                new BotCommand("start", "打开 Reze 私聊菜单"),
                new BotCommand("joinrequests", "查看指定群组的入群审批"),
                new BotCommand("reviewcases", "打开指定群组的处罚复核"),
                new BotCommand("mycases", "查看自己的近期处罚"),
                new BotCommand("appeal", "对自己的处罚提交申诉"),
                new BotCommand("myreports", "查看自己的举报记录")
        )).build());
    }
}
