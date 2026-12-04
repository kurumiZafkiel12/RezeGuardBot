package top.rezeguard;

import org.mybatis.spring.annotation.MapperScan;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.telegram.telegrambots.meta.TelegramBotsApi;
import org.telegram.telegrambots.meta.api.methods.GetMe;
import org.telegram.telegrambots.meta.api.methods.updates.SetWebhook;
import org.telegram.telegrambots.meta.generics.BotSession;
import org.telegram.telegrambots.updatesreceivers.DefaultBotSession;
import top.rezeguard.bot.TgLongPollingBot;
import top.rezeguard.bot.TgWebhookBot;
import top.rezeguard.bot.WebhookAccess;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.handleService.HighDefenseVerification;
import top.rezeguard.handleService.AdminModerationCommands;
import top.rezeguard.handleService.AntiRaidService;
import top.rezeguard.handleService.GroupGuardPolicyService;
import top.rezeguard.handleService.GroupControlStore;
import top.rezeguard.handleService.GroupChatLock;
import top.rezeguard.handleService.SuperAntiAdService;
import top.rezeguard.handleService.ModerationRules;
import top.rezeguard.handleService.ModerationDryRun;
import top.rezeguard.handleService.ReportInbox;
import top.rezeguard.handleService.PunishmentReview;
import top.rezeguard.handleService.ReviewNotifications;
import top.rezeguard.handleService.JoinRequestInbox;
import top.rezeguard.handleService.GovernanceContent;
import top.rezeguard.handleService.GovernanceFeed;
import top.rezeguard.handleService.ReportAlerts;
import top.rezeguard.handleService.ManagedSanctions;
import top.rezeguard.handleService.GroupResources;
import top.rezeguard.handleService.JoinRequestGate;
import top.rezeguard.handleService.AdminActionAlerts;
import top.rezeguard.handleService.DeletedAccountCleanup;
import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.util.Arrays;
import java.util.List;


@SpringBootApplication
@EnableCaching
@MapperScan("top.rezeguard.mapper")
public class TgBotApplication implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(TgBotApplication.class);

    @Autowired
    private TgLongPollingBot tgLongPollingBot;

    private BotSession pollingSession;

    @Autowired
    private TgWebhookBot tgWebhookBot;

    @Autowired
    private HighDefenseVerification highDefenseVerification;

    @Autowired private AntiRaidService antiRaidService;
    @Autowired private ReportInbox reportInbox;
    @Autowired private ReportAlerts reportAlerts;
    @Autowired private PunishmentReview punishmentReview;
    @Autowired private ReviewNotifications reviewNotifications;
    @Autowired private JoinRequestInbox joinRequestInbox;
    @Autowired private ModerationRules moderationRules;
    @Autowired private ModerationDryRun moderationDryRun;
    @Autowired private GroupGuardPolicyService groupGuardPolicyService;
    @Autowired private GroupControlStore groupControlStore;
    @Autowired private GroupChatLock groupChatLock;
    @Autowired private AdminModerationCommands adminModerationCommands;
    @Autowired private SuperAntiAdService superAntiAdService;
    @Autowired private GovernanceFeed governanceFeed;
    @Autowired private GovernanceContent governanceContent;
    @Autowired private ManagedSanctions managedSanctions;
    @Autowired private GroupResources community;
    @Autowired private JoinRequestGate joinGate;
    @Autowired private AdminActionAlerts adminAlerts;
    @Autowired private DeletedAccountCleanup deletedAccounts;

    private final List<String> allowed_Update = Arrays.asList("message", "edited_message", "channel_post", "edited_channel_post", "inline_query", "chosen_inline_result", "callback_query", "shipping_query", "pre_checkout_query", "poll", "poll_answer", "my_chat_member", "chat_member", "chat_join_request");

    @Bean
    public WebhookAccess webhookAccess() {
        return new WebhookAccess(BaseInfo.getBotMode(), BaseInfo.getWebhookSecret());
    }

    public static void main(String[] args) {
        SpringApplication.run(TgBotApplication.class, args);
    }

    @PostConstruct
    public void init() {
        tgLongPollingBot.getOptions().setAllowedUpdates(allowed_Update);
        log.info("AllowedUpdates属性设置完毕");
    }

    @Override
    public void run(String... args) throws Exception {
        highDefenseVerification.initialize();
        antiRaidService.initialize();
        reportInbox.initialize();
        reportAlerts.initialize();
        punishmentReview.initialize();
        joinRequestInbox.initialize();
        moderationDryRun.initialize();
        moderationRules.initialize();
        groupGuardPolicyService.initialize();
        groupControlStore.initialize();
        groupChatLock.initialize();
        adminModerationCommands.initialize();
        superAntiAdService.initialize();
        governanceFeed.initialize();
        governanceContent.initialize();
        managedSanctions.initialize();
        community.initialize();
        joinGate.initialize();
        adminAlerts.initialize();
        deletedAccounts.initialize();
        if ("longPolling".equals(BaseInfo.getBotMode())) {
            tgLongPollingBot.setBotToken(BaseInfo.getBotToken());
            BaseInfo.setTelegramBotIdentity(tgLongPollingBot.execute(new GetMe()));
            tgLongPollingBot.setBotName(BaseInfo.getBotName());
            tgLongPollingBot.setGroupCommands();
            TelegramBotsApi botsApi = new TelegramBotsApi(DefaultBotSession.class);
            pollingSession = botsApi.registerBot(tgLongPollingBot);
            highDefenseVerification.startRetries(tgLongPollingBot);
            antiRaidService.startRecovery(tgLongPollingBot);
            reviewNotifications.start(tgLongPollingBot);
            governanceFeed.start(tgLongPollingBot);
            managedSanctions.start(tgLongPollingBot);
            startCommunity(tgLongPollingBot);
            log.info("longPolling模式已启动");
        } else if ("webhook".equals(BaseInfo.getBotMode())) {
            tgWebhookBot.setBotToken(BaseInfo.getBotToken());
            BaseInfo.setTelegramBotIdentity(tgWebhookBot.execute(new GetMe()));
            tgWebhookBot.setGroupCommands();
            SetWebhook setWebhook = SetWebhook.builder().allowedUpdates(allowed_Update)
                    .url(BaseInfo.getBotPath()).secretToken(webhookAccess().secret()).build();
            if (!Boolean.TRUE.equals(tgWebhookBot.execute(setWebhook))) {
                throw new IllegalStateException("Telegram 未确认 Webhook 注册。");
            }
            highDefenseVerification.startRetries(tgWebhookBot);
            antiRaidService.startRecovery(tgWebhookBot);
            reviewNotifications.start(tgWebhookBot);
            governanceFeed.start(tgWebhookBot);
            managedSanctions.start(tgWebhookBot);
            startCommunity(tgWebhookBot);
            log.info("webhook模式已启动");
        } else {
            throw new Exception("请将配置填写完整");
        }
    }

    private void startCommunity(org.telegram.telegrambots.meta.bots.AbsSender sender) {
        reportAlerts.start(sender);
        community.start(sender);
        joinGate.start(sender);
        adminAlerts.start(sender);
        deletedAccounts.start(sender);
    }

    @PreDestroy
    void stopPolling() {
        if (pollingSession != null && pollingSession.isRunning()) {
            pollingSession.stop();
        }
    }

}
