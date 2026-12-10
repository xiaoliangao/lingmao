package com.lingmao.scm.module.system.dto;

/**
 * 我和钉钉的绑定（RFC 035 §3.2，头像菜单 › 绑定钉钉）。
 *
 * @param robotEnabled 机器人开着、钉钉配好了：能在钉钉里发数字绑定；关着时页面说"管理员还没开钉钉机器人"
 * @param bind         怎么对上的：CONFIRMED 本人确认（机器人认）/ NAME 按名字自动 / MANUAL 管理员手动选（这两种只收通知）；没对上是 null
 * @param dingName     对上的钉钉里的名字
 */
public record MyDingTalkVO(boolean robotEnabled, String bind, String dingName) {
}
