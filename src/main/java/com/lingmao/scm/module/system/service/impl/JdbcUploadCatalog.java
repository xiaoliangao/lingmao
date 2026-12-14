package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.jobs.HousekeepingTask;
import com.lingmao.scm.common.scope.DeploymentNamespace;
import com.lingmao.scm.module.system.service.UploadCatalog;
import com.lingmao.scm.module.system.service.UploadStore;
import com.lingmao.scm.security.LoginUser;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
public class JdbcUploadCatalog implements UploadCatalog, HousekeepingTask {
    private final JdbcTemplate jdbc;
    private final DeploymentNamespace namespace;
    private final UploadStore storage;
    public JdbcUploadCatalog(JdbcTemplate source, DeploymentNamespace namespace, UploadStore storage) {
        jdbc = new JdbcTemplate(java.util.Objects.requireNonNull(source.getDataSource())); jdbc.setQueryTimeout(5);
        this.namespace = namespace; this.storage = storage;
    }
    @Override public void begin(UploadStore.Slot slot) {
        jdbc.update("INSERT INTO sys_upload_file(file_url,thumb_url,tenant_key,owner_user_id,status) VALUES(?,?,?,?,'WRITING')",
                slot.url(), slot.thumbnailUrl(), namespace.tenant(), LoginUser.currentUserId());
    }
    @Override public void ready(UploadStore.Slot slot, UploadStore.Stored stored) {
        if (jdbc.update("UPDATE sys_upload_file SET status='READY',byte_size=?,sha256=?,thumb_url=?,touched_at=clock_timestamp() WHERE tenant_key=? AND file_url=? AND status='WRITING'",
                stored.bytes(), stored.sha256(), stored.thumbnailUrl(), namespace.tenant(), slot.url()) != 1)
            throw new BizException(409, "上传状态已变化，请重新上传");
    }
    @Override public void failed(UploadStore.Slot slot) {
        jdbc.update("UPDATE sys_upload_file SET status='DELETED',touched_at=clock_timestamp() WHERE tenant_key=? AND file_url=? AND status IN ('WRITING','READY')",
                namespace.tenant(), slot.url());
    }
    // 和 V33 的附件保护一致。刷新时间让较早开始的清理即使没看到新任务，也会跳过刚更新的行。
    @Override
    @Transactional
    public void saveWithReferences(List<String> urls, Runnable save) {
        if (!urls.isEmpty()) {
            List<String> states = new NamedParameterJdbcTemplate(jdbc).queryForList("""
                    WITH originals AS (
                        SELECT file_url FROM sys_upload_file
                        WHERE tenant_key=:tenant AND (file_url IN (:urls) OR thumb_url IN (:urls))
                        ORDER BY file_url FOR UPDATE
                    )
                    UPDATE sys_upload_file u SET touched_at=clock_timestamp()
                    FROM originals o WHERE u.file_url=o.file_url RETURNING u.status
                    """, Map.of("tenant", namespace.tenant(), "urls", urls), String.class);
            if (states.stream().anyMatch(status -> !"READY".equals(status))) {
                throw new BizException(409, "原件尚未上传完成或已清理，请重新上传");
            }
        }
        save.run();
    }

    @Override public String name() { return "upload-orphans"; }
    @Override public void runUntil(java.util.function.BooleanSupplier stopping) {
        if (stopping.getAsBoolean()) return;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(40);
        var slots = jdbc.query("""
                WITH candidates AS (
                    SELECT u.file_url FROM sys_upload_file u WHERE u.tenant_key=? AND
                        (u.status='DELETING' OR u.status IN ('WRITING','READY') AND u.touched_at<clock_timestamp()-interval '24 hours')
                         AND NOT EXISTS(SELECT 1 FROM stl_ocr_task o
                             WHERE o.files @> jsonb_build_array(jsonb_build_object('url',u.file_url))
                                OR (u.thumb_url IS NOT NULL AND o.files @> jsonb_build_array(jsonb_build_object('url',u.thumb_url))))
                         AND NOT EXISTS(SELECT 1 FROM tp_ocr_task o
                             WHERE o.files @> jsonb_build_array(jsonb_build_object('url',u.file_url))
                                OR (u.thumb_url IS NOT NULL AND o.files @> jsonb_build_array(jsonb_build_object('url',u.thumb_url))))
                         AND NOT EXISTS(SELECT 1 FROM biz_attachment a WHERE a.file_url IN (u.file_url,u.thumb_url) OR a.thumb_url IN (u.file_url,u.thumb_url))
                         AND NOT EXISTS(SELECT 1 FROM sup_supplier_cert c WHERE c.file_url IN (u.file_url,u.thumb_url))
                         AND NOT EXISTS(SELECT 1 FROM ctr_template_version t WHERE t.file_url=u.file_url)
                         AND NOT EXISTS(SELECT 1 FROM ctr_contract k WHERE k.file_url=u.file_url)
                    ORDER BY u.touched_at,u.file_url LIMIT 64 FOR UPDATE OF u SKIP LOCKED
                ) UPDATE sys_upload_file u SET status='DELETING',touched_at=clock_timestamp()
                  FROM candidates c WHERE u.file_url=c.file_url RETURNING u.file_url,u.thumb_url
                """, (row, n) -> new UploadStore.Slot(row.getString(1), row.getString(2)), namespace.tenant());
        for (var slot : slots) {
            if (stopping.getAsBoolean() || System.nanoTime() > deadline) break;
            try {
                storage.delete(slot);
                jdbc.update("UPDATE sys_upload_file SET status='DELETED',touched_at=clock_timestamp() WHERE tenant_key=? AND file_url=? AND status='DELETING'", namespace.tenant(), slot.url());
            } catch (IOException | RuntimeException failure) { log.warn("孤儿上传清理暂未完成，将在下一轮重试"); }
        }
    }
}
