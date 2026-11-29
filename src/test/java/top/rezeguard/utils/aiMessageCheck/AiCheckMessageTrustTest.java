package top.rezeguard.utils.aiMessageCheck;

import org.junit.jupiter.api.Test;
import java.util.List;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.junit.jupiter.api.extension.ExtendWith;
import top.rezeguard.entity.BotRecord;
import top.rezeguard.handleService.ModerationRules;
import top.rezeguard.sqlService.BotRecordService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AiCheckMessageTrustTest {
    @Mock private BotRecordService records;
    @Mock private ModerationRules rules;
    @InjectMocks private AiCheckMessage audit;

    @Test
    void observingAIVerdictDoesNotChangeTrustedOrViolationCounts() throws Exception {
        BotRecord record = new BotRecord();
        record.setNormalcount(4);
        when(rules.observing("-1001")).thenReturn(true);
        audit.handleAiVerdict(null, "-1001", "42", "name", List.of(1), record, "content", 10, "", "");
        verify(rules).observed("-1001", "42", 1, "AI 文字分数 10");
        verifyNoInteractions(records);
    }

    @Test
    void cleanTextIncreasesTextTrust() throws Exception {
        BotRecord record = new BotRecord();
        record.setNormalcount(4);
        audit.handleAiVerdict(null, "group", "user", "name", List.of(1), record, "content", 0, "", "");
        ArgumentCaptor<BotRecord> update = ArgumentCaptor.forClass(BotRecord.class);
        verify(records).updateRecordByGidAndUid(eq("group"), eq("user"), update.capture());
        assertEquals(5, update.getValue().getNormalcount());
    }
}
