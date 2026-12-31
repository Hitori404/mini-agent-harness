package com.xq.miniagent.workbench.convert;

import com.xq.miniagent.workbench.dto.ProfileDTO;
import com.xq.miniagent.workbench.mapper.ModelMapper.Stored;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Profile;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

/** 将显示字段与写入字段隔离，编号、加密结果和是否已配置均由服务端决定。 */
@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface WorkbenchConverter {

    /** 仅把已加密的凭据写入持久化投影。 */
    Stored toStored(ProfileDTO request, String id, String encryptedKey);

    /** 已保存的配置都有独立密钥，不向浏览器公开密文。 */
    @Mapping(target = "configured", constant = "true")
    Profile toProfile(Stored stored);
}
