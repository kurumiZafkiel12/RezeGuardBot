package top.rezeguard.bot;

import org.telegram.telegrambots.bots.DefaultBotOptions;

final class TelegramOptions {
    private TelegramOptions() {}

    static DefaultBotOptions create() {
        DefaultBotOptions options = new DefaultBotOptions();
        String local = System.getProperty("reze.telegram.local-api");
        if (local != null) {
            if (!local.matches("http://127\\.0\\.0\\.1:[0-9]{1,5}/bot")) {
                throw new IllegalArgumentException("The local Telegram API must use a loopback URL ending in /bot");
            }
            options.setBaseUrl(local);
        }
        return options;
    }
}
