package com.lingmao.scm.module.dev.entity;

/** 样衣状态（RFC 021 §3）：开发中 → 已转款（还能再转）；两个都能淘汰；淘汰的能恢复（转过款的回到已转款） */
public enum SampleStatus {
    DEVELOPING,
    CONVERTED,
    ELIMINATED
}
