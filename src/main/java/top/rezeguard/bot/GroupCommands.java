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
                new BotCommand("ban", "封禁成员，支持 10m、2h、1d"),
                new BotCommand("tempban", "临时封禁成员，到期自动恢复"),
                new BotCommand("governance", "设置日志频道及高级防垃圾（群主）"),
                new BotCommand("community", "设置门外审批、Bio 抽检和欢迎语"),
                new BotCommand("rules", "查看或设置群规"),
                new BotCommand("notes", "查看或管理快捷标签资料"),
                new BotCommand("zombies", "扫描已知成员中的疑似注销账号"),
                new BotCommand("dban", "删除原消息并封禁"),
                new BotCommand("unban", "解除封禁"),
                new BotCommand("mute", "禁言成员，支持 10m、2h、1d"),
                new BotCommand("dmute", "删除原消息并禁言"),
                new BotCommand("unmute", "解除成员发言限制"),
                new BotCommand("kick", "移出成员并允许重新加入"),
                new BotCommand("lockall", "锁定全群默认发言权限"),
                new BotCommand("unlockall", "恢复 Reze 锁群前的权限"),
                new BotCommand("slowmode", "设置 Reze 发言间隔，0 为关闭"),
                new BotCommand("info", "在私聊查看成员违规画像"),
                new BotCommand("bansticker", "回复贴纸拦截整套贴纸包"),
                new BotCommand("unbansticker", "回复贴纸放行整套贴纸包")
        );

        sender.execute(SetMyCommands.builder().scope(new BotCommandScopeAllChatAdministrators())
                .commands(commands).build());
        sender.execute(SetMyCommands.builder().scope(new BotCommandScopeAllPrivateChats()).commands(Arrays.asList(
                new BotCommand("start", "打开 Reze 私聊菜单"),
                new BotCommand("rules", "输入群组 ID 查看群规"),
                new BotCommand("joinrequests", "查看指定群组的入群审批"),
                new BotCommand("reviewcases", "打开指定群组的处罚复核"),
                new BotCommand("mycases", "查看自己的近期处罚"),
                new BotCommand("appeal", "对自己的处罚提交申诉"),
                new BotCommand("myreports", "查看自己的举报记录")
        )).build());
    }
}
