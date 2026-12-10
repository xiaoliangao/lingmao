package com.lingmao.scm.module.system.service;

import com.lingmao.scm.common.excel.ImportPreview;
import com.lingmao.scm.common.excel.ImportResult;
import com.lingmao.scm.common.excel.ImportSource;

import java.util.function.Function;
import java.util.function.Supplier;

/** 调用前已经查过业务权限和导入目标；解析从不在写事务里做。 */
public interface FileImportService {

    /**
     * 导入：source 是传上来的文件或页面上改好的表（RFC 034），幂等的指纹是文件内容或规整后的表（ImportSource.fingerprint）。
     * parse 读表、检查（不写库），write 在一个事务里写库，和成功回执一起提交
     */
    <P> ImportResult execute(String operation, String scope, String permission, ImportSource source, Object options,
                             Supplier<P> parse, Function<P, ImportResult> write);

    /**
     * 预览（RFC 034 §2.3）：权限和导入一样；跑一遍和导入同一个 parse，在检查的终点停下，不写库、不记回执。
     * source 要是 ImportSource.preview 造的
     */
    ImportPreview preview(String permission, ImportSource source, Supplier<?> parse);
}
