package top.rezeguard.bot;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class CommonFunctionStartTest {
    @Test
    void recognizesPlainAndAddressedStartCommands() {
        assertEquals("", CommonFunction.startPayload("/start", "RezeGuardBot"));
        assertEquals("", CommonFunction.startPayload("/start@rezeguardbot", "RezeGuardBot"));
        assertEquals("start", CommonFunction.startPayload("/start@RezeGuardBot start", "RezeGuardBot"));
    }

    @Test
    void preservesGroupSettingsAndVerificationPayloads() {
        assertEquals("_groupId-1000123", CommonFunction.startPayload("/start _groupId-1000123", "RezeGuardBot"));
        assertEquals("_intoGroupInfo-1000123and456",
                CommonFunction.startPayload("/start@RezeGuardBot _intoGroupInfo-1000123and456", "RezeGuardBot"));
    }

    @Test
    void ignoresOrdinaryTextAndCommandsAddressedToOtherBots() {
        assertNull(CommonFunction.startPayload("please start _groupId-1000123", "RezeGuardBot"));
        assertNull(CommonFunction.startPayload("/start@OtherBot start", "RezeGuardBot"));
    }
}