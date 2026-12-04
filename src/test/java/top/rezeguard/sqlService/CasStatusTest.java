package top.rezeguard.sqlService;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CasStatusTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "200|{\"ok\":true,\"result\":{\"offenses\":2}}|BANNED",
            "404|{\"ok\":false,\"error_code\":404}|NOT_LISTED",
            "200|{\"ok\":false,\"error_code\":404}|NOT_LISTED",
            "401|{\"ok\":false,\"error_code\":401}|UNAVAILABLE",
            "200|{\"ok\":false,\"error_code\":401}|UNAVAILABLE",
            "503|{\"ok\":false}|UNAVAILABLE",
            "200|{\"ok\":true,\"result\":null}|UNAVAILABLE"
    })
    void classifiesAResponseWithoutConfusingOutagesWithAConfirmedClearResult(
            int code, String payload, GlobalBanService.CasStatus expected) throws Exception {
        assertEquals(expected, GlobalBanService.casStatus(code, mapper.readTree(payload)));
    }
}
