package top.rezeguard.utils.groupCaptch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.PhotoSize;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.bots.AbsSender;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.sqlService.GroupInfoService;

import java.util.List;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ClearOtherInfoTest {
    @Mock private GroupInfoService groups;
    @Mock private AbsSender sender;
    @InjectMocks private ClearOtherInfo cleanup;

    @Test
    void clearsOriginalJoinLeavePhotoAndPinNoticesOnlyWhenEnabled() throws Exception {
        GroupInfoWithBLOBs settings = new GroupInfoWithBLOBs();
        settings.setClearinfoflag("close");
        when(groups.selAllByGroupId("-1001")).thenReturn(settings);
        Message join = message(1);
        join.setNewChatMembers(List.of(new User(42L, "Member", false)));
        cleanup.clearAdviceInfo(sender, update(join));
        verifyNoInteractions(sender);

        settings.setClearinfoflag("open");
        Message leave = message(2);
        leave.setLeftChatMember(new User(42L, "Member", false));
        Message photo = message(3);
        photo.setNewChatPhoto(List.of(new PhotoSize()));
        Message pin = message(4);
        pin.setPinnedMessage(message(99));
        Message photoRemoved = message(5);
        photoRemoved.setDeleteChatPhoto(true);
        for (Message notice : List.of(join, leave, photo, pin, photoRemoved)) {
            cleanup.clearAdviceInfo(sender, update(notice));
            verify(sender).execute(new DeleteMessage("-1001", notice.getMessageId()));
        }
        cleanup.clearAdviceInfo(sender, update(message(6)));
        verifyNoMoreInteractions(sender);
    }

    private Message message(int id) {
        Message message = new Message();
        message.setChat(new Chat(-1001L, "supergroup"));
        message.setMessageId(id);
        return message;
    }

    private Update update(Message message) {
        Update update = new Update();
        update.setMessage(message);
        return update;
    }
}
