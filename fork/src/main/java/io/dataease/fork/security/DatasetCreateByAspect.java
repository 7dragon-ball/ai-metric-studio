package io.dataease.fork.security;

import io.dataease.api.dataset.union.DatasetGroupInfoDTO;
import io.dataease.fork.context.ForkRequestContext;
import org.apache.commons.lang3.StringUtils;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.springframework.stereotype.Component;

/**
 * 新建主题库/文件夹 insert 前写入平台 username 到 create_by（须在 DE save() 写 userId 之后）。
 */
@Aspect
@Component
public class DatasetCreateByAspect {

    @Before("execution(* io.dataease.dataset.manage.DatasetGroupManage.innerSave(..)) && args(dto)")
    public void applyCreateBy(DatasetGroupInfoDTO dto) {
        if (dto == null) {
            return;
        }
        String username = ForkRequestContext.getUsername();
        if (StringUtils.isNotBlank(username)) {
            dto.setCreateBy(username);
            dto.setUpdateBy(username);
        }
    }
}
