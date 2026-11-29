package top.rezeguard.utils.aiMessageCheck;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.junit.jupiter.api.extension.ExtendWith;
import top.rezeguard.entity.BotRecord;
import top.rezeguard.sqlService.BotRecordService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AiCheckMessageTrustTest {
    @Mock private BotRecordService records;
    @InjectMocks private AiCheckMessage audit;

    @Test
    void cleanMediaDoesNotIncreaseTextTrust() throws Exception {
        assertNull(normalCountAfter("media"));
    }

    @Test
    void cleanTextIncreasesTextTrust() throws Exception {
        assertEquals(5, normalCountAfter("text"));
    }

    private Integer normalCountAfter(String source) throws Exception {
        BotRecord record = new BotRecord();
        record.setNormalcount(4);
        audit.handleAiVerdict(null, "group", "user", "name", 1, record, "content", 0, "", "", source);
        ArgumentCaptor<BotRecord> update = ArgumentCaptor.forClass(BotRecord.class);
        verify(records).updateRecordByGidAndUid(eq("group"), eq("user"), update.capture());
        return update.getValue().getNormalcount();
    }
}
