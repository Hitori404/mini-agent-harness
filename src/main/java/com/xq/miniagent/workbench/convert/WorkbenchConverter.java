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
    @Mapping(target = "streaming", expression = "java(request.streaming() != null ? request.streaming() : previous == null || previous.streaming())")
    @Mapping(target = "tools", expression = "java(request.tools() != null ? request.tools() : previous == null || previous.tools())")
    @Mapping(target = "images", expression = "java(request.images() != null ? request.images() : previous != null && previous.images())")
    @Mapping(target = "files", expression = "java(request.files() != null ? request.files() : previous != null && previous.files())")
    @Mapping(target = "name", source = "request.name")
    @Mapping(target = "url", source = "request.url")
    @Mapping(target = "model", source = "request.model")
    @Mapping(target = "contextTokens", source = "request.contextTokens")
    @Mapping(target = "id", source = "id")
    @Mapping(target = "encryptedKey", source = "encryptedKey")
    Stored toStored(ProfileDTO request, String id, String encryptedKey, Stored previous);

    /** 已保存的配置都有独立密钥，不向浏览器公开密文。 */
    @Mapping(target = "configured", constant = "true")
    Profile toProfile(Stored stored);
}
