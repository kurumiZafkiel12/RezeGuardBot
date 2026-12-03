package top.rezeguard.bot;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

public final class WebhookAccess {
    private final boolean enabled;
    private final String secret;

    public WebhookAccess(String mode, String secret) {
        enabled = "webhook".equals(mode);
        if (enabled && (secret == null || !secret.matches("[A-Za-z0-9_-]{1,256}"))) {
            throw new IllegalArgumentException("Webhook 模式需要合法的 botConfig.secretToken 或 REZE_WEBHOOK_SECRET。");
        }
        this.secret = secret;
    }

    public boolean enabled() {
        return enabled;
    }

    public String secret() {
        return secret;
    }

    public boolean accepts(String supplied) {
        return enabled && supplied != null && MessageDigest.isEqual(
                secret.getBytes(StandardCharsets.US_ASCII), supplied.getBytes(StandardCharsets.UTF_8));
    }
}
