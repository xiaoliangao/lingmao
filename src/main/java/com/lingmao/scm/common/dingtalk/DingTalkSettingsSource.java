package com.lingmao.scm.common.dingtalk;

/**
 * 钉钉参数从哪来（RFC 022 §3）：系统模块实现（管理后台填的优先，没填用部署配置），{@link DingTalkClient} 每次发之前问一次，
 * 管理后台改了立刻生效、不用重启
 */
public interface DingTalkSettingsSource {

    /** 现在用的参数；没配好也返回（{@link DingTalkSettings#usable()} 是 false） */
    DingTalkSettings current();
}
