package top.rezeguard.utils;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
class ReplyLegalTest {
    final ReplyLegal validator = new ReplyLegal();
    @ParameterizedTest @ValueSource(strings={"x===0 0 12 * * ?&&crontab=OnlySendMessage、hello、abc", "x===0 0 12 * * ?&&crontab=OnlySendMessage、hello、-1", "x===0 0 12 * * ?&&crontab=OnlySendMessage、hello、999999999999", "x===0 0 12 * * ?&&crontab=Unknown、hello、10", "x===reply&&del=x=2", "x===reply&&del=x=-1、y=2", "x===reply&&welcome=no", "x===reply&&", "===reply", "x===line1\n\nline2", "x===line1\r\n\r\nline2", "x===photo= https://example.com/a.jpg", "x===video=https://"})
    void rejectsRulesThatCannotExecuteSafely(String rule) { assertFalse(validator.validateRule(rule), rule); }
    @ParameterizedTest @ValueSource(strings={"[===reply", "(===reply"})
    void rejectsInvalidRegex(String rule) { assertFalse(validator.validateRule(rule)); }
    @ParameterizedTest @ValueSource(strings={"x===reply", "x===line1\nline2", "x===reply&&del=x=0、y=10", "x===hello&&welcome=20", "x===0 0 12 * * ?&&crontab=OnlySendMessage、hello、0", "x===reply&&photo=https://example.com/a.jpg"})
    void preservesSupportedRules(String rule) { assertTrue(validator.validateRule(rule), rule); }
}
