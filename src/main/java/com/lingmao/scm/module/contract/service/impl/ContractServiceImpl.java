package com.lingmao.scm.module.contract.service.impl;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.lingmao.scm.common.doc.StatusCas;
import com.lingmao.scm.common.doc.StatusFlow;
import com.lingmao.scm.common.excel.ExcelPreview;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.exception.ErrorCodes;
import com.lingmao.scm.common.file.FileUrlSigner;
import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.common.seq.SerialNoGenerator;
import com.lingmao.scm.module.biz.dto.AttachmentVO;
import com.lingmao.scm.module.biz.dto.DocActionReq;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.service.AttachmentService;
import com.lingmao.scm.module.biz.service.DocLogService;
import com.lingmao.scm.module.contract.dto.ContractCreatedVO;
import com.lingmao.scm.module.contract.dto.ContractDetailVO;
import com.lingmao.scm.module.contract.dto.ContractPreviewReq;
import com.lingmao.scm.module.contract.dto.ContractPreviewVO;
import com.lingmao.scm.module.contract.dto.ContractQuery;
import com.lingmao.scm.module.contract.dto.ContractRowVO;
import com.lingmao.scm.module.contract.dto.ContractSignReq;
import com.lingmao.scm.module.contract.entity.Contract;
import com.lingmao.scm.module.contract.entity.ContractFill;
import com.lingmao.scm.module.contract.entity.ContractSource;
import com.lingmao.scm.module.contract.entity.ContractStatus;
import com.lingmao.scm.module.contract.entity.ContractTemplate;
import com.lingmao.scm.module.contract.entity.ContractTemplateVersion;
import com.lingmao.scm.module.contract.mapper.ContractMapper;
import com.lingmao.scm.module.contract.mapper.ContractTemplateMapper;
import com.lingmao.scm.module.contract.mapper.ContractTemplateVersionMapper;
import com.lingmao.scm.module.contract.service.ContractService;
import com.lingmao.scm.module.system.dto.FileVO;
import com.lingmao.scm.module.system.service.FileService;
import com.lingmao.scm.module.system.service.UserService;
import com.lingmao.scm.security.DataScope;
import com.lingmao.scm.security.FieldPermissions;
import com.lingmao.scm.security.LoginUser;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

import static com.lingmao.scm.module.contract.entity.ContractStatus.SIGNED;
import static com.lingmao.scm.module.contract.entity.ContractStatus.VOIDED;
import static com.lingmao.scm.module.contract.entity.ContractStatus.WAIT_SIGN;

/**
 * 合同（RFC 020）。
 * <ul>
 *   <li>生成：ContractSources 从单据、供应商档案取数 → ContractExcel 照模板写一份 Excel 存起来 → 插一行；
 *       值和明细表另存一份在 fill_values（详情照它显示，以后模板、供应商资料再改也不变）</li>
 *   <li>一张单据只有一份有效合同：先查一遍给好看的提示，部分唯一索引兜底（两人同时点，后提交的 1002）</li>
 *   <li>状态只按 FLOW 走；单据反审核被合同拦住靠 ContractReferrers</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class ContractServiceImpl implements ContractService {

    static final StatusFlow<ContractStatus> FLOW = StatusFlow.of(ContractStatus.class)
            .on("sign", WAIT_SIGN, SIGNED).to(SIGNED)
            .on("void", WAIT_SIGN, SIGNED).to(VOIDED)
            .build();

    static final String EDIT = "contract:contract:edit";
    static final String SIGNED_FILES = "SIGNED";
    static final String NO_PLACEHOLDER = "（确认后自动编号）";
    private static final String ACCOUNT = "乙方账号";

    private final ContractMapper contractMapper;
    private final ContractTemplateMapper templateMapper;
    private final ContractTemplateVersionMapper versionMapper;
    private final ContractSources sources;
    private final SerialNoGenerator serialNoGenerator;
    private final FileService fileService;
    private final FileUrlSigner signer;
    private final AttachmentService attachmentService;
    private final DocLogService docLogService;
    private final UserService userService;
    private final Clock clock;

    // ---------------------------------------------------------------- 查询

    @Override
    public PageResult<ContractRowVO> page(ContractQuery query) {
        IPage<ContractRowVO> page = contractMapper.selectRowPage(query.toPage(), query, DataScope.current(query.isMine()));
        fillRows(page.getRecords());
        return PageResult.of(page);
    }

    @Override
    public List<ContractRowVO> ofSource(ContractSource sourceType, long sourceId) {
        sources.checkVisible(sourceType, sourceId);
        List<ContractRowVO> rows = contractMapper.selectRowsBySource(sourceType.name(), sourceId);
        fillRows(rows);
        return rows;
    }

    @Override
    public ContractDetailVO detail(long id) {
        ContractRowVO row = contractMapper.selectRow(id);
        Contract c = row == null ? null : contractMapper.selectById(id);
        if (c == null) {
            throw new BizException(404, "合同不存在");
        }
        checkVisible(c);
        FieldPermissions.require(ContractSources.priceAuthority(c.getSourceType()));
        ContractDetailVO vo = new ContractDetailVO();
        org.springframework.beans.BeanUtils.copyProperties(row, vo);
        ContractTemplateVersion v = versionMapper.selectById(c.getTemplateVersionId());
        vo.setValues(shown(c.getFillValues().values(), v.getPlaceholders()));
        vo.setDetail(v.getPlaceholders().contains(ContractPlaceholders.DETAIL) ? c.getFillValues().detail() : null);
        vo.setMissing(c.getMissing() == null || c.getMissing().isBlank() ? List.of() : List.of(c.getMissing().split("、")));
        fillFile(vo, c.getFileUrl());
        vo.setSignedFiles(attachmentService.list(BizType.CONTRACT, id, SIGNED_FILES));
        vo.setSignedBy(c.getSignedBy());
        vo.setVoidReason(c.getVoidReason());
        vo.setVoidBy(c.getVoidBy());
        vo.setVoidTime(c.getVoidTime());
        vo.setVersion(c.getVersion());
        Map<Long, String> names = userService.nicknames(Stream.of(c.getCreateBy(), c.getSignedBy(), c.getVoidBy())
                .filter(Objects::nonNull).toList());
        vo.setCreateByName(names.get(c.getCreateBy()));
        vo.setSignedByName(names.get(c.getSignedBy()));
        vo.setVoidByName(names.get(c.getVoidBy()));
        vo.setActions(LoginUser.hasAuthority(EDIT) ? FLOW.actions(c.getStatus()) : List.of());
        vo.setLogs(docLogService.list(BizType.CONTRACT, id));
        return vo;
    }

    @Override
    public ExcelPreview.Book excel(long id) {
        Contract c = contractMapper.selectById(id);
        if (c == null) {
            throw new BizException(404, "合同不存在");
        }
        checkVisible(c);
        FieldPermissions.require(ContractSources.priceAuthority(c.getSourceType()));
        return ContractExcel.preview(fileService.localPath(c.getFileUrl())
                .orElseThrow(() -> new BizException(404, "服务器上找不到合同 " + c.getNo() + " 的 Excel 了")));
    }

    // ---------------------------------------------------------------- 生成

    @Override
    public ContractPreviewVO preview(ContractPreviewReq req) {
        Prepared p = prepare(req, NO_PLACEHOLDER);
        ContractPreviewVO vo = new ContractPreviewVO();
        vo.setTemplateId(p.template().getId());
        vo.setTemplateName(p.template().getName());
        vo.setTemplateVersionNo(p.version().getVersionNo());
        vo.setAmount(p.draft().amount());
        vo.setValues(shown(p.draft().values(), p.version().getPlaceholders()));
        vo.setDetail(p.version().getPlaceholders().contains(ContractPlaceholders.DETAIL) ? p.draft().detail() : null);
        vo.setMissing(p.missing());
        vo.setProblems(p.problems());
        return vo;
    }

    @Override
    @Transactional
    public ContractCreatedVO create(ContractPreviewReq req) {
        Prepared p = prepare(req, null);
        if (!p.problems().isEmpty()) {
            throw new BizException(String.join("；", p.problems()));
        }
        // 查过了再取号：不能生成的不白占一个号
        String no = serialNoGenerator.daily(BizType.CONTRACT.prefix(null));
        p.draft().values().put("合同编号", no);
        ContractFill fill = new ContractFill(p.draft().values(), p.draft().detail());
        byte[] xlsx = ContractExcel.render(templateContent(p.version()), fill);
        FileVO saved = fileService.save(no + ".xlsx", xlsx);

        Contract c = new Contract();
        c.setNo(no);
        c.setCompanyId(p.draft().companyId());
        c.setSourceType(p.draft().source());
        c.setSourceId(p.draft().sourceId());
        c.setSourceNo(p.draft().sourceNo());
        c.setSupplierId(p.draft().supplierId());
        c.setTemplateVersionId(p.version().getId());
        c.setSignDate(p.signDate());
        c.setAmount(p.draft().amount());
        c.setFileUrl(signer.strip(saved.url()));
        c.setFillValues(fill);
        c.setMissing(p.missing().isEmpty() ? null : truncate(String.join("、", p.missing()), 500));
        c.setStatus(WAIT_SIGN);
        c.setVersion(0);
        try {
            contractMapper.insert(c);
        } catch (DuplicateKeyException e) {
            throw new BizException(ErrorCodes.STATE_CHANGED, "这张单据刚有人生成了合同，请刷新");
        }
        docLogService.add(BizType.CONTRACT, c.getId(), "create", null, WAIT_SIGN,
                "从 " + p.draft().sourceNo() + " 生成，模板「" + p.template().getName() + "」V" + p.version().getVersionNo());
        return new ContractCreatedVO(c.getId(), no);
    }

    /** 预览和生成共用：权限、模板、取数、不能生成的原因、待手填项 */
    private record Prepared(ContractTemplate template, ContractTemplateVersion version, ContractSources.Draft draft,
                            LocalDate signDate, List<String> missing, List<String> problems) {
    }

    private Prepared prepare(ContractPreviewReq req, String no) {
        FieldPermissions.require(ContractSources.priceAuthority(req.getSourceType()));
        ContractTemplate t = templateMapper.selectById(req.getTemplateId());
        if (t == null) {
            throw new BizException(404, "模板不存在");
        }
        if (t.getKind() != req.getSourceType().getKind()) {
            throw new BizException("这是" + t.getKind().getLabel() + "模板，这张单据要用" + req.getSourceType().getKind().getLabel() + "模板");
        }
        ContractTemplateVersion v = versionMapper.selectLive(t.getId());
        if (t.getStatus() != 1 || v == null) {
            throw new BizException("模板「" + t.getName() + "」停用了，换一个");
        }
        LocalDate signDate = req.getSignDate() != null ? req.getSignDate() : LocalDate.now(clock);
        ContractSources.Draft draft = sources.draft(req.getSourceType(), req.getSourceId(), no, signDate);
        List<String> problems = new ArrayList<>(draft.problems());
        Contract live = contractMapper.selectLiveBySource(req.getSourceType().name(), req.getSourceId());
        if (live != null) {
            problems.add("这张单据已经有一份有效合同 " + live.getNo() + "，要重出先作废它");
        }
        List<String> missing = v.getPlaceholders().stream()
                .filter(n -> !ContractPlaceholders.DETAIL.equals(n) && !"合同编号".equals(n))
                .filter(n -> draft.values().getOrDefault(n, "").isBlank())
                .toList();
        return new Prepared(t, v, draft, signDate, missing, problems);
    }

    private byte[] templateContent(ContractTemplateVersion v) {
        try {
            return Files.readAllBytes(fileService.localPath(v.getFileUrl())
                    .orElseThrow(() -> new BizException("模板文件找不到了，请重新上传模板「" + v.getFileName() + "」")));
        } catch (IOException e) {
            throw new BizException("模板文件读不了，请重新上传模板「" + v.getFileName() + "」");
        }
    }

    // ---------------------------------------------------------------- 签回、作废

    @Override
    @Transactional
    public int sign(long id, ContractSignReq req) {
        Contract c = lock(id);
        FLOW.next("sign", c.getStatus());
        if (!Objects.equals(c.getVersion(), req.getVersion())) {
            throw new BizException(ErrorCodes.STATE_CHANGED, "合同刚被别人改过，请刷新");
        }
        attachmentService.replace(BizType.CONTRACT, id, SIGNED_FILES, req.getFiles());
        LocalDate date = req.getSignedDate() != null ? req.getSignedDate()
                : c.getSignedDate() != null ? c.getSignedDate() : LocalDate.now(clock);
        if (date.isAfter(LocalDate.now(clock))) {
            throw new BizException("签回日期不能晚于今天");
        }
        StatusCas.update(contractMapper, new Contract(),
                StatusCas.of(Contract::getId, id, Contract::getStatus, c.getStatus(), SIGNED)
                        .set(Contract::getSignedDate, date)
                        .set(Contract::getSignedBy, LoginUser.currentUserId())
                        .eq(Contract::getVersion, req.getVersion())
                        .setSql("version = version + 1"));
        docLogService.add(BizType.CONTRACT, id, "sign", c.getStatus(), SIGNED,
                (c.getStatus() == WAIT_SIGN ? "传了签回件 " : "换了签回件，现在 ") + req.getFiles().size() + " 份，签回日期 " + date);
        return c.getVersion() + 1;
    }

    @Override
    @Transactional
    public void voidContract(long id, DocActionReq req) {
        Contract c = lock(id);
        FLOW.next("void", c.getStatus());
        if (req.reason() == null || req.reason().isBlank()) {
            throw new BizException("请写作废原因");
        }
        StatusCas.update(contractMapper, new Contract(),
                StatusCas.of(Contract::getId, id, Contract::getStatus, c.getStatus(), VOIDED)
                        .set(Contract::getVoidReason, req.reason().strip())
                        .set(Contract::getVoidBy, LoginUser.currentUserId())
                        .set(Contract::getVoidTime, OffsetDateTime.now(clock))
                        .eq(Contract::getVersion, req.version())
                        .setSql("version = version + 1"));
        docLogService.add(BizType.CONTRACT, id, "void", c.getStatus(), VOIDED, req.reason().strip());
    }

    private Contract lock(long id) {
        Contract c = contractMapper.lockById(id);
        if (c == null) {
            throw new BizException(404, "合同不存在");
        }
        checkVisible(c);
        FieldPermissions.require(ContractSources.priceAuthority(c.getSourceType()));
        return c;
    }

    // ---------------------------------------------------------------- 工具

    /** 能看：我生成的（数据范围），或者来源单据我看得到 */
    private void checkVisible(Contract c) {
        if (!DataScope.current(false).canSee(c.getCreateBy())) {
            sources.checkVisible(c.getSourceType(), c.getSourceId());
        }
    }

    /** 模板用到的占位符按模板里的顺序列出来；乙方账号没有银行权限的遮住 */
    private static Map<String, String> shown(Map<String, String> values, Collection<String> used) {
        boolean bank = FieldPermissions.has(FieldPermissions.BANK);
        Map<String, String> out = new LinkedHashMap<>();
        for (String n : used) {
            if (ContractPlaceholders.DETAIL.equals(n)) {
                continue;
            }
            String v = values.getOrDefault(n, "");
            out.put(n, ACCOUNT.equals(n) && !bank ? mask(v) : v);
        }
        return out;
    }

    /** 前 4 后 4（同供应商详情）；8 位以内全遮 */
    static String mask(String account) {
        if (account == null || account.isEmpty()) {
            return account;
        }
        return account.length() <= 8 ? "****" : account.substring(0, 4) + "****" + account.substring(account.length() - 4);
    }

    /** 名字、金额权限 */
    private void fillRows(List<ContractRowVO> rows) {
        Map<Long, String> names = userService.nicknames(rows.stream().map(ContractRowVO::getCreateBy).filter(Objects::nonNull).toList());
        boolean cost = FieldPermissions.has(FieldPermissions.COST);
        boolean production = FieldPermissions.has(FieldPermissions.PRODUCTION);
        for (ContractRowVO r : rows) {
            r.setCreateByName(names.get(r.getCreateBy()));
            boolean visible = r.getSourceType() == ContractSource.PURCHASE_ORDER ? cost : production;
            // 合同文件含单价、金额，下载权限和详情一致，不能绕过对应的看价权限。
            fillFile(r, visible ? r.getFileUrl() : null);
            if (!visible) {
                r.setAmount(null);
            }
        }
    }

    /** 文件地址由列表 SQL 一次取齐，列表、来源单页签和详情共用签名与文件名口径 */
    private void fillFile(ContractRowVO row, String url) {
        boolean exists = url != null && !url.isBlank();
        row.setFileUrl(exists ? signer.sign(url) : null);
        row.setFileName(exists ? row.getNo() + " " + row.getTemplateName() + ".xlsx" : null);
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
