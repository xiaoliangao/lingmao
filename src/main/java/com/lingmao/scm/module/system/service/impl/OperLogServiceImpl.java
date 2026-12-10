package com.lingmao.scm.module.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.module.system.dto.OperLogQuery;
import com.lingmao.scm.module.system.entity.SysOperLog;
import com.lingmao.scm.module.system.mapper.SysOperLogMapper;
import com.lingmao.scm.module.system.service.OperLogService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
public class OperLogServiceImpl implements OperLogService {

    private final SysOperLogMapper sysOperLogMapper;
    private final com.lingmao.scm.module.system.mapper.SysUserMapper sysUserMapper;

    @Override
    public void record(String module, String action, String target, Throwable error) {
        try {
            SysOperLog log = new SysOperLog();
            log.setModule(module);
            log.setAction(action);
            log.setMethod("DingTalkRobot");
            log.setRequestMethod("DINGTALK");
            log.setRequestUri(target);
            log.setSuccess(error == null);
            log.setErrorMsg(error == null ? null
                    : error instanceof com.lingmao.scm.common.exception.BizException b ? "Business error " + b.getCode()
                    : error.getClass().getSimpleName());
            log.setCostMs(0);
            log.setTraceId(org.slf4j.MDC.get(com.lingmao.scm.common.log.TraceIdFilter.MDC_KEY));
            Long userId = com.lingmao.scm.security.LoginUser.currentUserId();
            if (userId != null) {
                log.setUserId(userId);
                var user = sysUserMapper.selectById(userId);
                log.setUsername(user == null ? null : user.getUsername());
            }
            sysOperLogMapper.insert(log);
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(OperLogServiceImpl.class).warn("操作日志写入失败: {}.{}", module, action, e);
        }
    }

    @Override
    public PageResult<SysOperLog> page(OperLogQuery query) {
        LambdaQueryWrapper<SysOperLog> wrapper = new LambdaQueryWrapper<SysOperLog>()
                .like(StringUtils.hasText(query.getUsername()), SysOperLog::getUsername, query.getUsername())
                .eq(StringUtils.hasText(query.getModule()), SysOperLog::getModule, query.getModule())
                .eq(query.getSuccess() != null, SysOperLog::getSuccess, query.getSuccess())
                .orderByDesc(SysOperLog::getId);
        return PageResult.of(sysOperLogMapper.selectPage(query.toPage(), wrapper));
    }
}
