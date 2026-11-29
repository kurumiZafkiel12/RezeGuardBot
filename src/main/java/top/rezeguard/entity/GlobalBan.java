package top.rezeguard.entity;

public class GlobalBan {
    private Long rid;
    private String userid;
    private String reason;
    private String sourcegroupid;
    private String createtime;

    public Long getRid() {
        return rid;
    }

    public void setRid(Long rid) {
        this.rid = rid;
    }

    public String getUserid() {
        return userid;
    }

    public void setUserid(String userid) {
        this.userid = userid;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public String getSourcegroupid() {
        return sourcegroupid;
    }

    public void setSourcegroupid(String sourcegroupid) {
        this.sourcegroupid = sourcegroupid;
    }

    public String getCreatetime() {
        return createtime;
    }

    public void setCreatetime(String createtime) {
        this.createtime = createtime;
    }
}
