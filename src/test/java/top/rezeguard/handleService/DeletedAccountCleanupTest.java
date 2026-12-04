package top.rezeguard.handleService;

import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.objects.User;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeletedAccountCleanupTest {
    @Test
    void requiresTheWholePlaceholderProfileBeforeAnAccountCanBecomeACandidate() {
        User user = new User();
        user.setFirstName("Deleted Account");
        user.setIsBot(false);
        assertTrue(DeletedAccountCleanup.looksDeleted(user));

        user.setUserName("claimed_profile");
        assertFalse(DeletedAccountCleanup.looksDeleted(user));
        user.setUserName(null);
        user.setLastName("Displayed surname");
        assertFalse(DeletedAccountCleanup.looksDeleted(user));
        user.setLastName(null);
        user.setIsBot(true);
        assertFalse(DeletedAccountCleanup.looksDeleted(user));
    }
}
