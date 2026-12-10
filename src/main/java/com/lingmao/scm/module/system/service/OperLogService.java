package com.lingmao.scm.module.system.service;

import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.module.system.dto.OperLogQuery;
import com.lingmao.scm.module.system.entity.SysOperLog;

/** 操作日志：接口上的由切面写；不经接口的入口（钉钉机器人，RFC 035）用 {@link #record} 写 */
public interface OperLogService {

    /**
     * 不经接口的操作记一条（钉钉机器人替本人审单）：人取当前身份（SecurityContext），请求方式记 DINGTALK。
     * 写不进去只记日志，不影响操作本身
     */
    void record(String module, String action, boolean success, String errorMsg);


    PageResult<SysOperLog> page(OperLogQuery query);
}
