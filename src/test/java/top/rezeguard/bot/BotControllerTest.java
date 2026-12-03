package top.rezeguard.bot;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.telegram.telegrambots.meta.api.objects.Update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class BotControllerTest {
    @Test
    void pollingModeDoesNotAcceptWebhookUpdates() {
        TgWebhookBot bot = mock(TgWebhookBot.class);
        BotController controller = new BotController(bot, new WebhookAccess("longPolling", null));
        assertEquals(HttpStatus.NOT_FOUND, controller.onWebhookUpdateReceived(null, new Update()).getStatusCode());
        verifyNoInteractions(bot);
    }

    @Test
    void webhookRequiresTheConfiguredSecretBeforeDispatching() {
        TgWebhookBot bot = mock(TgWebhookBot.class);
        BotController controller = new BotController(bot, new WebhookAccess("webhook", "test_secret"));
        Update update = new Update();
        assertEquals(HttpStatus.FORBIDDEN, controller.onWebhookUpdateReceived(null, update).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, controller.onWebhookUpdateReceived("wrong", update).getStatusCode());
        verifyNoInteractions(bot);
        assertEquals(HttpStatus.OK, controller.onWebhookUpdateReceived("test_secret", update).getStatusCode());
        verify(bot).onWebhookUpdateReceived(update);
        assertThrows(IllegalArgumentException.class, () -> new WebhookAccess("webhook", null));
    }
}
