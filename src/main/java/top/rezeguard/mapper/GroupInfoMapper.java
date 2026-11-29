package top.rezeguard.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.springframework.stereotype.Repository;
import top.rezeguard.entity.GroupInfo;
import top.rezeguard.entity.GroupInfoExample;
import top.rezeguard.entity.GroupInfoWithBLOBs;

@Repository
public interface GroupInfoMapper {
    @Select("SELECT groupId, groupName FROM groupinfo "
            + "WHERE FIND_IN_SET(#{userId}, REPLACE(ownerAndAnonymousAdmins, '|', ',')) > 0 "
            + "ORDER BY groupName, groupId LIMIT #{limit} OFFSET #{offset}")
    List<GroupInfo> selectBoundGroups(@Param("userId") long userId, @Param("limit") int limit,
                                     @Param("offset") long offset);

    long countByExample(GroupInfoExample example);

    int deleteByExample(GroupInfoExample example);

    int deleteByPrimaryKey(Integer id);

    int insert(GroupInfoWithBLOBs record);

    int insertSelective(GroupInfoWithBLOBs record);

    List<GroupInfoWithBLOBs> selectByExampleWithBLOBs(GroupInfoExample example);

    List<GroupInfo> selectByExample(GroupInfoExample example);

    GroupInfoWithBLOBs selectByPrimaryKey(Integer id);

    int updateByExampleSelective(@Param("record") GroupInfoWithBLOBs record, @Param("example") GroupInfoExample example);

    int updateByExampleWithBLOBs(@Param("record") GroupInfoWithBLOBs record, @Param("example") GroupInfoExample example);

    int updateByExample(@Param("record") GroupInfo record, @Param("example") GroupInfoExample example);

    int updateByPrimaryKeySelective(GroupInfoWithBLOBs record);

    int updateByPrimaryKeyWithBLOBs(GroupInfoWithBLOBs record);

    int updateByPrimaryKey(GroupInfo record);
}