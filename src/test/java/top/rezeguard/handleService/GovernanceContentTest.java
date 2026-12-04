package top.rezeguard.handleService;

import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.objects.MessageEntity;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GovernanceContentTest {
    @Test
    void recognizesHiddenLinksAndBareTelegramInvites() {
        MessageEntity hidden = new MessageEntity();
        hidden.setType("text_link");
        hidden.setUrl("https://hidden.example/ad");

        assertEquals(List.of("https://hidden.example/ad", "t.me/+invite"),
                GovernanceContent.urls("入群 t.me/+invite。", List.of(hidden)));
    }

    @Test
    void normalizesInternationalizedAndFullyQualifiedDomains() {
        assertEquals("xn--bcher-kva.de", GovernanceContent.domain(" Bücher.de. "));
        assertThrows(IllegalArgumentException.class, () -> GovernanceContent.domain("https://example.com"));
        assertThrows(IllegalArgumentException.class, () -> GovernanceContent.domain(".example.com"));
    }

    @Test
    void scriptThresholdIgnoresPunctuationAndShortOrMostlyTargetLanguageMessages() {
        assertTrue(GovernanceContent.nonTargetScript("привет мир!"));
        assertTrue(GovernanceContent.nonTargetScript("این یک پیام آزمایشی است"));
        assertFalse(GovernanceContent.nonTargetScript("你好世界，这是群公告 ABC привет"));
        assertFalse(GovernanceContent.nonTargetScript("مرحبا"));
    }
}
