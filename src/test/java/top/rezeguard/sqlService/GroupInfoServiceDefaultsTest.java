package top.rezeguard.sqlService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.handleService.HighDefenseVerification;
import top.rezeguard.mapper.GroupInfoMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class GroupInfoServiceDefaultsTest {
    @Mock private GroupInfoMapper mapper;
    @InjectMocks private GroupInfoService service;

    @Test
    void newSupergroupEnablesFloodAndResumableVerification() {
        GroupInfoWithBLOBs group = new GroupInfoWithBLOBs();
        group.setGroupid("-1001234567890");
        service.addGroup(group, true);

        verify(mapper).insertSelective(group);
        assertEquals("open", group.getAntifloodflag());
        assertEquals("3,5", group.getAntifloodsetting());
        assertTrue(HighDefenseVerification.enabled(group));
    }

    @Test
    void ordinaryGroupDoesNotEnableSupergroupVerification() {
        GroupInfoWithBLOBs group = new GroupInfoWithBLOBs();
        group.setGroupid("-1234");
        service.addGroup(group, false);
        assertEquals("open", group.getAntifloodflag());
        assertFalse(HighDefenseVerification.enabled(group));
    }

    @Test
    void existingSettingsUpdateNeverResetsProtection() {
        GroupInfoWithBLOBs patch = new GroupInfoWithBLOBs();
        patch.setGroupname("Renamed");
        service.updateSelectiveByChatId(patch, "-1001");
        assertNull(patch.getIntogroupcheckflag());
        assertNull(patch.getAntifloodflag());
        assertNull(patch.getCaptchamode());
    }
}
