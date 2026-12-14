package com.lingmao.scm.module.techpack.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.file.FileUrlSigner;
import com.lingmao.scm.common.llm.OcrFile;
import com.lingmao.scm.common.llm.OcrTable;
import com.lingmao.scm.common.llm.OcrTaskVO;
import com.lingmao.scm.common.llm.TableRecognizer;
import com.lingmao.scm.common.llm.VisionClient;
import com.lingmao.scm.common.llm.VisionSettings;
import com.lingmao.scm.module.system.service.AiModelService;
import com.lingmao.scm.module.system.service.AiSwitchService;
import com.lingmao.scm.module.system.service.UploadCatalog;
import com.lingmao.scm.module.techpack.dto.BomRecognizeReq;
import com.lingmao.scm.module.techpack.entity.BomOcrTask;
import com.lingmao.scm.module.techpack.mapper.BomOcrTaskMapper;
import com.lingmao.scm.security.LoginUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;

@Component
@RequiredArgsConstructor
class BomRecognition {
    private final BomOcrTaskMapper ocrTaskMapper;
    private final AiModelService aiModelService;
    private final AiSwitchService aiSwitchService;
    private final UploadCatalog uploadCatalog;
    private final FileUrlSigner fileUrlSigner;
    private final BomRecognizer recognizer;
    private final Clock clock;

    boolean enabled() {
        return aiSwitchService.enabled() && aiModelService.vision().isPresent();
    }

    OcrTaskVO recognize(long id, BomRecognizeReq req) {
        // AI 功能的总开关也管识别（RFC 022 §7）：关着不调模型
        if (!aiSwitchService.enabled()) {
            throw new BizException("AI 功能关着：请管理员在 管理后台 › AI 功能 里打开");
        }
        VisionSettings settings = aiModelService.vision()
                .orElseThrow(() -> new BizException("识别用的模型还没配：请管理员在 管理后台 › AI 功能 里填好"));
        List<OcrFile> files = req.files().stream()
                .map(f -> new OcrFile(fileUrlSigner.strip(f.getUrl()), f.getName(), f.getSize())).toList();
        List<BomRecognizer.Page> pages = recognizer.pages(files);
        BomOcrTask task = new BomOcrTask();
        task.setPackId(id);
        task.setFiles(files);
        task.setPages(pages.size());
        task.setModel(settings.model());
        task.setCreateBy(LoginUser.currentUserId());
        long t0 = System.nanoTime();
        BomRecognizer.Recognized r;
        try {
            r = recognizer.recognize(settings, pages);
        } catch (VisionClient.VisionException e) {
            task.setStatus(BomOcrTask.FAILED);
            task.setError("识别失败：" + e.getMessage());
            task.setDurationMs((int) ((System.nanoTime() - t0) / 1_000_000));
            uploadCatalog.saveWithReferences(files.stream().map(OcrFile::url).toList(), () -> ocrTaskMapper.insert(task));
            throw new BizException(task.getError());
        }
        task.setStatus(BomOcrTask.DONE);
        task.setResult(r.table());
        task.setInputTokens(r.inputTokens());
        task.setOutputTokens(r.outputTokens());
        task.setDurationMs((int) ((System.nanoTime() - t0) / 1_000_000));
        uploadCatalog.saveWithReferences(files.stream().map(OcrFile::url).toList(), () -> ocrTaskMapper.insert(task));
        if (r.table().rows().isEmpty()) {
            throw new BizException("照片里没认出表格：拍清楚、拍全一点再试（PDF 是扫描件的，换清楚点的）");
        }
        return new OcrTaskVO(task.getId(), signed(files), pages.size(), settings.model(), r.table().rows(), r.table().unclear(),
                r.inputTokens(), r.outputTokens(), task.getDurationMs());
    }

    private List<OcrFile> signed(List<OcrFile> files) {
        return files.stream().map(f -> new OcrFile(fileUrlSigner.sign(f.url()), f.name(), f.size())).toList();
    }

    BomOcrTask checked(long packId, long taskId) {
        BomOcrTask task = ocrTaskMapper.selectById(taskId);
        if (task == null || task.getPackId() != packId || BomOcrTask.FAILED.equals(task.getStatus())) {
            throw new BizException(404, "没有这次识别，重新识别一下");
        }
        return task;
    }

    void confirm(BomOcrTask task, List<List<String>> rows) {
        task.setConfirmed(new OcrTable(rows, null));
        task.setEditedCells(TableRecognizer.editedCells(task.getResult().rows(), rows));
        task.setConfirmTime(OffsetDateTime.now(clock));
        task.setStatus(BomOcrTask.CONFIRMED);
        ocrTaskMapper.updateById(task);
    }

    void delete(long id) {
        ocrTaskMapper.delete(new LambdaQueryWrapper<BomOcrTask>().eq(BomOcrTask::getPackId, id));
    }
}
