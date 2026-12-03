package top.rezeguard.sqlService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import top.rezeguard.entity.GroupInfo;
import top.rezeguard.entity.GroupInfoExample;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.mapper.GroupInfoMapper;
import top.rezeguard.handleService.HighDefenseVerification;

import java.util.List;

@Service
@Transactional
public class GroupInfoService {

    public static final String DEFAULT_FLOOD_SETTING = "3,5";

    @Autowired
    private GroupInfoMapper groupInfoMapper;

    @CacheEvict(value = "groupinfo", key = "#record.groupid")
    public boolean addGroup(GroupInfoWithBLOBs record, boolean supergroup) {
        if (record.getAntifloodflag() == null) record.setAntifloodflag("open");
        if (record.getAntifloodsetting() == null) record.setAntifloodsetting(DEFAULT_FLOOD_SETTING);
        if (supergroup && record.getIntogroupcheckflag() == null) {
            record.setIntogroupcheckflag("open");
            if (record.getCaptchamode() == null) record.setCaptchamode(HighDefenseVerification.MODE);
        }
        return groupInfoMapper.insertSelective(record) > 0;
    }

    @Transactional(propagation = Propagation.NEVER)
    public boolean selGroup(String chatId) {
        GroupInfoExample example = new GroupInfoExample();
        GroupInfoExample.Criteria criteria = example.createCriteria();
        criteria.andGroupidEqualTo(chatId);
        if (groupInfoMapper.countByExample(example) > 0) {
            return false;
        }
        return true;
    }

    @CacheEvict(value = "groupinfo", key = "#chatId")
    public boolean updateSelectiveByChatId(GroupInfoWithBLOBs groupInfoWithBLOBs, String chatId) {
        GroupInfoExample example = new GroupInfoExample();
        GroupInfoExample.Criteria criteria = example.createCriteria();
        criteria.andGroupidEqualTo(chatId);
        return groupInfoMapper.updateByExampleSelective(groupInfoWithBLOBs, example) > 0;
    }

    public List<GroupInfo> listBoundGroups(long userId, int limit, long offset) {
        return groupInfoMapper.selectBoundGroups(userId, limit, offset);
    }

    @Cacheable(value = "groupinfo", key = "#groupId")
    @Transactional(propagation = Propagation.NEVER)
    public GroupInfoWithBLOBs selAllByGroupId(String groupId){
        GroupInfoExample example = new GroupInfoExample();
        GroupInfoExample.Criteria criteria = example.createCriteria();
        criteria.andGroupidEqualTo(groupId);
        List<GroupInfoWithBLOBs> list = groupInfoMapper.selectByExampleWithBLOBs(example);
        if (!list.isEmpty()){
            return list.get(0);
        }
        return null;
    }

}