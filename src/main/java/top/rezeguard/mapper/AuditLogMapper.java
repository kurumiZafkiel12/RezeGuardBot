package top.rezeguard.mapper;

import org.apache.ibatis.annotations.Param;
import top.rezeguard.entity.AuditLog;

import java.util.List;

public interface AuditLogMapper {

    int insert(AuditLog auditLog);

    List<AuditLog> latestByGroup(@Param("groupId") String groupId,
                                 @Param("actions") List<String> actions, @Param("limit") int limit);

    int deleteOlderThan(@Param("threshold") String threshold);

    List<AuditLog> selByGidAndUid(@Param("groupId") String groupId, @Param("userId") String userId, @Param("limit") int limit);
}
