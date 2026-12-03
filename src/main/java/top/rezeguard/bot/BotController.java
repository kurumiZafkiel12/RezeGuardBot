package top.rezeguard.bot;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.telegram.telegrambots.meta.api.objects.Update;

@RestController
public class BotController {
    private final TgWebhookBot tgWebhookBot;
    private final WebhookAccess access;

    public BotController(TgWebhookBot tgWebhookBot, WebhookAccess access) {
        this.tgWebhookBot = tgWebhookBot;
        this.access = access;
    }

    @PostMapping("/rezeguardbot")
    public ResponseEntity<Void> onWebhookUpdateReceived(
            @RequestHeader(value = "X-Telegram-Bot-Api-Secret-Token", required = false) String secret,
            @RequestBody Update update) {
        if (!access.enabled()) return ResponseEntity.notFound().build();
        if (!access.accepts(secret)) return ResponseEntity.status(403).build();
        tgWebhookBot.onWebhookUpdateReceived(update);
        return ResponseEntity.ok().build();
    }
}
