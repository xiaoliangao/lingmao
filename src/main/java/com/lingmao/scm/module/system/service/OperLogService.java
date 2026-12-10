package com.lingmao.scm.module.system.service;

import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.module.system.dto.OperLogQuery;
import com.lingmao.scm.module.system.entity.SysOperLog;

/** 操作日志：接口上的由切面写；不经接口的入口（钉钉机器人，RFC 035）用 {@link #record} 写 */
public interface OperLogService {

    /**
     * 不经接口的操作记一条（钉钉机器人替本人审单）：人取当前身份（SecurityContext），请求方式记 DINGTALK，
     * target 记在请求地址那一列（如 dingtalk://ORDER/12，和网页的 /api/orders/12/audit 一样能看出是哪张单）。
     * error 是 null 算成功；出错只记错误码或异常类名（和网页的操作日志一样，业务报错的原话可能带单价、金额）。
     * 写不进去只记日志，不影响操作本身
     */
    void record(String module, String action, String target, Throwable error);


    PageResult<SysOperLog> page(OperLogQuery query);
}
