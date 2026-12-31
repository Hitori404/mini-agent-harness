package com.xq.miniagent.task.convert;

import com.xq.miniagent.task.entity.ApprovalEntity;
import com.xq.miniagent.task.vo.ApprovalPreviewVO;
import com.xq.miniagent.task.vo.ApprovalVO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

/** 审批接口不暴露内部主键、校验值及会话归属字段。 */
@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ApprovalConverter {

    /** 将已鉴权的申请与允许展示的预览组合，历史查询不传预览。 */
    @Mapping(target = "status", source = "row.approvalStatus")
    ApprovalVO toVO(ApprovalEntity row, ApprovalPreviewVO preview);
}
