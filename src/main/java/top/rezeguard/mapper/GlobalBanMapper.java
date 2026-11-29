package top.rezeguard.mapper;

import org.apache.ibatis.annotations.Param;
import top.rezeguard.entity.GlobalBan;

public interface GlobalBanMapper {

    int insert(GlobalBan globalBan);

    GlobalBan selByUserId(@Param("userId") String userId);

    int countByUserId(@Param("userId") String userId);
}
