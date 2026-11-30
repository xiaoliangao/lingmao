package com.lingmao.scm.module.contract.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.lingmao.scm.common.excel.ExcelPreview;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.exception.ErrorCodes;
import com.lingmao.scm.common.file.FileUrlSigner;
import com.lingmao.scm.module.contract.dto.PlaceholderVO;
import com.lingmao.scm.module.contract.dto.TemplateQuery;
import com.lingmao.scm.module.contract.dto.TemplateRowVO;
import com.lingmao.scm.module.contract.dto.TemplateUploadVO;
import com.lingmao.scm.module.contract.dto.TemplateVersionVO;
import com.lingmao.scm.module.contract.entity.Contract;
import com.lingmao.scm.module.contract.entity.ContractKind;
import com.lingmao.scm.module.contract.entity.ContractTemplate;
import com.lingmao.scm.module.contract.entity.ContractTemplateVersion;
import com.lingmao.scm.module.contract.mapper.ContractMapper;
import com.lingmao.scm.module.contract.mapper.ContractTemplateMapper;
import com.lingmao.scm.module.contract.mapper.ContractTemplateVersionMapper;
import com.lingmao.scm.module.contract.service.ContractTemplateService;
import com.lingmao.scm.module.system.dto.FileVO;
import com.lingmao.scm.module.system.service.FileService;
import com.lingmao.scm.module.system.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 合同模板（RFC 020 §2）：上传时读出占位符，不认识的拒收；更新出新版本，旧版本停用但留着。
 * 文件存上传目录（FileService.save），表里记不带签名的地址
 */
@Service
@RequiredArgsConstructor
public class ContractTemplateServiceImpl implements ContractTemplateService {

    private static final int MAX_BYTES = 10 * 1024 * 1024;

    private final ContractTemplateMapper templateMapper;
    private final ContractTemplateVersionMapper versionMapper;
    private final ContractMapper contractMapper;
    private final FileService fileService;
    private final FileUrlSigner signer;
    private final UserService userService;

    @Override
    public List<TemplateRowVO> list(TemplateQuery query) {
        List<ContractTemplate> templates = templateMapper.selectList(Wrappers.<ContractTemplate>lambdaQuery()
                .eq(query.getKind() != null, ContractTemplate::getKind, query.getKind())
                .eq(query.isEnabledOnly(), ContractTemplate::getStatus, 1)
                .orderByAsc(ContractTemplate::getKind).orderByAsc(ContractTemplate::getName));
        if (templates.isEmpty()) {
            return List.of();
        }
        List<ContractTemplateVersion> versions = versionMapper.selectList(Wrappers.<ContractTemplateVersion>lambdaQuery()
                .in(ContractTemplateVersion::getTemplateId, templates.stream().map(ContractTemplate::getId).toList()));
        Map<Long, Integer> used = used(versions.stream().map(ContractTemplateVersion::getId).toList());
        Map<Long, ContractTemplateVersion> live = versions.stream().filter(v -> v.getStatus() == 1)
                .collect(Collectors.toMap(ContractTemplateVersion::getTemplateId, v -> v));
        Map<Long, Integer> usedByTemplate = new HashMap<>();
        versions.forEach(v -> usedByTemplate.merge(v.getTemplateId(), used.getOrDefault(v.getId(), 0), Integer::sum));
        Map<Long, String> names = userService.nicknames(live.values().stream().map(ContractTemplateVersion::getCreateBy)
                .filter(Objects::nonNull).toList());
        List<TemplateRowVO> out = new ArrayList<>();
        for (ContractTemplate t : templates) {
            ContractTemplateVersion v = live.get(t.getId());
            if (query.isEnabledOnly() && v == null) {
                continue;
            }
            TemplateRowVO vo = new TemplateRowVO();
            vo.setId(t.getId());
            vo.setKind(t.getKind());
            vo.setName(t.getName());
            vo.setStatus(t.getStatus());
            vo.setRemark(t.getRemark());
            vo.setUsedCount(usedByTemplate.getOrDefault(t.getId(), 0));
            if (v != null) {
                vo.setVersionId(v.getId());
                vo.setVersionNo(v.getVersionNo());
                vo.setFileName(v.getFileName());
                vo.setFileUrl(signer.sign(v.getFileUrl()));
                vo.setPlaceholders(v.getPlaceholders());
                vo.setUploadBy(v.getCreateBy());
                vo.setUploadByName(names.get(v.getCreateBy()));
                vo.setUploadTime(v.getCreateTime());
            }
            out.add(vo);
        }
        return out;
    }

    @Override
    public List<TemplateVersionVO> versions(long id) {
        getTemplate(id);
        List<ContractTemplateVersion> versions = versionMapper.selectList(Wrappers.<ContractTemplateVersion>lambdaQuery()
                .eq(ContractTemplateVersion::getTemplateId, id).orderByDesc(ContractTemplateVersion::getVersionNo));
        Map<Long, Integer> used = used(versions.stream().map(ContractTemplateVersion::getId).toList());
        Map<Long, String> names = userService.nicknames(versions.stream().map(ContractTemplateVersion::getCreateBy)
                .filter(Objects::nonNull).toList());
        return versions.stream().map(v -> {
            TemplateVersionVO vo = new TemplateVersionVO();
            vo.setId(v.getId());
            vo.setVersionNo(v.getVersionNo());
            vo.setFileName(v.getFileName());
            vo.setFileUrl(signer.sign(v.getFileUrl()));
            vo.setPlaceholders(v.getPlaceholders());
            vo.setStatus(v.getStatus());
            vo.setRemark(v.getRemark());
            vo.setCreateBy(v.getCreateBy());
            vo.setCreateByName(names.get(v.getCreateBy()));
            vo.setCreateTime(v.getCreateTime());
            vo.setUsedCount(used.getOrDefault(v.getId(), 0));
            return vo;
        }).toList();
    }

    @Override
    public ExcelPreview.Book excel(long versionId) {
        ContractTemplateVersion v = versionMapper.selectById(versionId);
        if (v == null) {
            throw new BizException(404, "模板版本不存在");
        }
        return ContractExcel.preview(fileService.localPath(v.getFileUrl())
                .orElseThrow(() -> new BizException(404, "服务器上找不到 " + v.getFileName() + " 了，请重新上传")));
    }

    @Override
    public List<PlaceholderVO> placeholders() {
        return ContractPlaceholders.vos();
    }

    @Override
    @Transactional
    public TemplateUploadVO create(MultipartFile file, ContractKind kind, String name, String remark) {
        if (kind == null) {
            throw new BizException("请选适用单据：采购合同还是加工合同");
        }
        String n = name == null ? "" : name.strip();
        if (n.isEmpty() || n.length() > 100) {
            throw new BizException("模板名称要填，最多 100 个字");
        }
        Upload up = read(file, kind);
        if (templateMapper.exists(Wrappers.<ContractTemplate>lambdaQuery().eq(ContractTemplate::getKind, kind).eq(ContractTemplate::getName, n))) {
            throw new BizException("已经有叫「" + n + "」的" + kind.getLabel() + "模板了；要换文件请点它的「更新」");
        }
        ContractTemplate t = new ContractTemplate();
        t.setKind(kind);
        t.setName(n);
        t.setStatus(1);
        t.setRemark(trim(remark, 255));
        try {
            templateMapper.insert(t);
        } catch (DuplicateKeyException e) {
            throw new BizException(ErrorCodes.STATE_CHANGED, "刚有人导入了同名的模板，请刷新");
        }
        insertVersion(t.getId(), 1, up, null);
        return new TemplateUploadVO(t.getId(), 1);
    }

    @Override
    @Transactional
    public TemplateUploadVO newVersion(long id, MultipartFile file, String remark) {
        ContractTemplate t = templateMapper.selectForUpdate(id);
        if (t == null) {
            throw new BizException(404, "模板不存在");
        }
        Upload up = read(file, t.getKind());
        int next = versionMapper.maxVersionNo(id) + 1;
        versionMapper.retire(id);
        insertVersion(id, next, up, trim(remark, 255));
        return new TemplateUploadVO(id, next);
    }

    @Override
    public void enable(long id) {
        setStatus(id, 1);
    }

    @Override
    public void disable(long id) {
        setStatus(id, 0);
    }

    @Override
    @Transactional
    public void delete(long id) {
        getTemplate(id);
        List<Long> versionIds = versionMapper.selectList(Wrappers.<ContractTemplateVersion>lambdaQuery()
                .eq(ContractTemplateVersion::getTemplateId, id)).stream().map(ContractTemplateVersion::getId).toList();
        if (!versionIds.isEmpty() && contractMapper.exists(Wrappers.<Contract>lambdaQuery().in(Contract::getTemplateVersionId, versionIds))) {
            throw new BizException(ErrorCodes.HAS_DOWNSTREAM, "这个模板出过合同，只能停用");
        }
        versionMapper.delete(Wrappers.<ContractTemplateVersion>lambdaQuery().eq(ContractTemplateVersion::getTemplateId, id));
        templateMapper.deleteById(id);
    }

    private ContractTemplate getTemplate(long id) {
        ContractTemplate t = templateMapper.selectById(id);
        if (t == null) {
            throw new BizException(404, "模板不存在");
        }
        return t;
    }

    private record Upload(String fileName, byte[] bytes, List<String> placeholders) {
    }

    /** 检查上传的模板：.xlsx、不超 10MB、占位符都认识、{{明细}} 最多一个 */
    private Upload read(MultipartFile file, ContractKind kind) {
        if (file == null || file.isEmpty()) {
            throw new BizException("请选模板文件（.xlsx）");
        }
        String fileName = Objects.requireNonNullElse(file.getOriginalFilename(), "模板.xlsx");
        if (!fileName.toLowerCase(Locale.ROOT).endsWith(".xlsx")) {
            throw new BizException("模板要是 .xlsx 文件；.xls 的请在 Excel 里另存为 .xlsx");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new BizException("模板文件最大 10MB");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new BizException("文件读不了，请重新上传");
        }
        ContractExcel.Scan scan = ContractExcel.scan(bytes);
        Set<String> known = ContractPlaceholders.namesFor(kind);
        List<String> unknown = scan.names().stream().filter(n -> !known.contains(n)).toList();
        if (!unknown.isEmpty()) {
            throw new BizException(ErrorCodes.BIZ_ERROR, "不认识的占位符：" + String.join("、", unknown)
                    + "。能用的占位符见模板页下面的表", unknown);
        }
        if (scan.detailCount() > 1) {
            throw new BizException("{{明细}} 只能写一个，这份模板写了 " + scan.detailCount() + " 个");
        }
        return new Upload(fileName, bytes, scan.names());
    }

    private void insertVersion(long templateId, int no, Upload up, String remark) {
        FileVO saved = fileService.save(up.fileName(), up.bytes());
        ContractTemplateVersion v = new ContractTemplateVersion();
        v.setTemplateId(templateId);
        v.setVersionNo(no);
        v.setFileUrl(signer.strip(saved.url()));
        v.setFileName(up.fileName());
        v.setPlaceholders(up.placeholders());
        v.setStatus(1);
        v.setRemark(remark);
        try {
            versionMapper.insert(v);
        } catch (DuplicateKeyException e) {
            throw new BizException(ErrorCodes.STATE_CHANGED, "刚有人更新了这个模板，请刷新");
        }
    }

    private void setStatus(long id, int status) {
        getTemplate(id);
        ContractTemplate patch = new ContractTemplate();
        patch.setId(id);
        patch.setStatus(status);
        templateMapper.updateById(patch);
    }

    private Map<Long, Integer> used(List<Long> versionIds) {
        if (versionIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Integer> out = new HashMap<>();
        for (Map<String, Object> r : versionMapper.countUsed(versionIds)) {
            out.put(((Number) r.get("id")).longValue(), ((Number) r.get("n")).intValue());
        }
        return out;
    }

    private static String trim(String s, int max) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String t = s.strip();
        if (t.length() > max) {
            throw new BizException("说明最多 " + max + " 个字");
        }
        return t;
    }
}
