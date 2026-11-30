package com.lingmao.scm.module.contract.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.lingmao.scm.TestIdentity;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.file.FileUrlSigner;
import com.lingmao.scm.common.seq.SerialNoGenerator;
import com.lingmao.scm.module.biz.dto.AttachmentReq;
import com.lingmao.scm.module.biz.dto.DocActionReq;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.service.AttachmentService;
import com.lingmao.scm.module.biz.service.DocLogService;
import com.lingmao.scm.module.contract.dto.ContractPreviewReq;
import com.lingmao.scm.module.contract.dto.ContractPreviewVO;
import com.lingmao.scm.module.contract.dto.ContractSignReq;
import com.lingmao.scm.module.contract.entity.Contract;
import com.lingmao.scm.module.contract.entity.ContractFill;
import com.lingmao.scm.module.contract.entity.ContractKind;
import com.lingmao.scm.module.contract.entity.ContractSource;
import com.lingmao.scm.module.contract.entity.ContractStatus;
import com.lingmao.scm.module.contract.entity.ContractTemplate;
import com.lingmao.scm.module.contract.entity.ContractTemplateVersion;
import com.lingmao.scm.module.contract.mapper.ContractMapper;
import com.lingmao.scm.module.contract.mapper.ContractTemplateMapper;
import com.lingmao.scm.module.contract.mapper.ContractTemplateVersionMapper;
import com.lingmao.scm.module.system.service.FileService;
import com.lingmao.scm.module.system.service.UserService;
import com.lingmao.scm.security.FieldPermissions;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 合同（RFC 020 §4、§5，PRD §6.11.2 验收 2、3、5、6） */
@ExtendWith(MockitoExtension.class)
class ContractServiceImplTest {

    private static final long USER = 7L;

    @Mock
    private ContractMapper contractMapper;
    @Mock
    private ContractTemplateMapper templateMapper;
    @Mock
    private ContractTemplateVersionMapper versionMapper;
    @Mock
    private ContractSources sources;
    @Mock
    private SerialNoGenerator serialNoGenerator;
    @Mock
    private FileService fileService;
    @Mock
    private FileUrlSigner signer;
    @Mock
    private AttachmentService attachmentService;
    @Mock
    private DocLogService docLogService;
    @Mock
    private UserService userService;

    private ContractServiceImpl service;

    @BeforeAll
    static void tableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Contract.class);
    }

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-11-30T02:00:00Z"), ZoneId.of("Asia/Shanghai"));
        service = new ContractServiceImpl(contractMapper, templateMapper, versionMapper, sources, serialNoGenerator, fileService, signer,
                attachmentService, docLogService, userService, clock);
        TestIdentity.login(USER, List.of(ContractServiceImpl.EDIT, FieldPermissions.COST, "data:all"));
    }

    @AfterEach
    void logout() {
        TestIdentity.clear();
    }

    /**
     * 规则：预览不拦，不能生成的原因都列出来（单据没审核 + 已有有效合同）；模板用到、取不到值的进待手填项；
     * 没有银行权限的，乙方账号遮成前 4 后 4
     */
    @Test
    void preview_listsProblemsMissingAndMasksAccount() {
        template(ContractKind.PURCHASE, List.of("合同编号", "乙方", "乙方账号", "乙方地址", "明细", "金额"));
        when(sources.draft(eq(ContractSource.PURCHASE_ORDER), eq(11L), any(), any()))
                .thenReturn(draft(List.of("单据还没审核，审核以后才能生成合同")));
        Contract live = new Contract();
        live.setNo("HT202611290001");
        when(contractMapper.selectLiveBySource("PURCHASE_ORDER", 11L)).thenReturn(live);

        ContractPreviewVO vo = service.preview(req());

        assertThat(vo.getProblems()).containsExactly("单据还没审核，审核以后才能生成合同",
                "这张单据已经有一份有效合同 HT202611290001，要重出先作废它");
        assertThat(vo.getMissing()).containsExactly("乙方地址");
        assertThat(vo.getValues()).containsEntry("乙方账号", "6222****0123").containsEntry("合同编号", ContractServiceImpl.NO_PLACEHOLDER)
                .doesNotContainKey("明细");
        assertThat(vo.getDetail()).isNotNull();
    }

    /** 规则：有不能生成的原因就报错，不取单号、不写文件 */
    @Test
    void create_withProblems_rejectedBeforeTakingNumber() {
        template(ContractKind.PURCHASE, List.of("乙方"));
        when(sources.draft(eq(ContractSource.PURCHASE_ORDER), eq(11L), any(), any()))
                .thenReturn(draft(List.of("供应商「示例面料厂」没填统一社会信用代码，先到供应商资料里补上")));

        assertThatThrownBy(() -> service.create(req())).isInstanceOf(BizException.class).hasMessageContaining("先到供应商资料里补上");
        verify(serialNoGenerator, never()).daily(anyString());
        verify(fileService, never()).save(anyString(), any());
        verify(contractMapper, never()).insert(any(Contract.class));
    }

    /** 规则：待签回的传了签回件变已签回（签回日期默认今天）；作废要写原因 */
    @Test
    void sign_thenVoidNeedsReason() {
        Contract c = new Contract();
        c.setId(3L);
        c.setSourceType(ContractSource.PURCHASE_ORDER);
        c.setStatus(ContractStatus.WAIT_SIGN);
        c.setVersion(2);
        c.setCreateBy(USER);
        when(contractMapper.lockById(3L)).thenReturn(c);
        when(contractMapper.update(any(Contract.class), any())).thenReturn(1);
        AttachmentReq file = new AttachmentReq();
        file.setUrl("/files/signed.pdf");
        file.setName("签回.pdf");
        ContractSignReq req = new ContractSignReq();
        req.setVersion(2);
        req.setFiles(List.of(file));

        assertThat(service.sign(3L, req)).isEqualTo(3);
        verify(attachmentService).replace(BizType.CONTRACT, 3L, ContractServiceImpl.SIGNED_FILES, List.of(file));
        verify(docLogService).add(eq(BizType.CONTRACT), eq(3L), eq("sign"), eq(ContractStatus.WAIT_SIGN), eq(ContractStatus.SIGNED),
                eq("传了签回件 1 份，签回日期 2026-11-30"));

        c.setStatus(ContractStatus.SIGNED);
        assertThatThrownBy(() -> service.voidContract(3L, new DocActionReq(3, " "))).hasMessageContaining("请写作废原因");
    }

    private void template(ContractKind kind, List<String> placeholders) {
        ContractTemplate t = new ContractTemplate();
        t.setId(2L);
        t.setKind(kind);
        t.setName("物料采购合同");
        t.setStatus(1);
        when(templateMapper.selectById(2L)).thenReturn(t);
        ContractTemplateVersion v = new ContractTemplateVersion();
        v.setId(20L);
        v.setVersionNo(1);
        v.setPlaceholders(placeholders);
        when(versionMapper.selectLive(2L)).thenReturn(v);
    }

    private static ContractSources.Draft draft(List<String> problems) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("合同编号", ContractServiceImpl.NO_PLACEHOLDER);
        values.put("乙方", "示例面料厂");
        values.put("乙方账号", "6222021234567890123");
        values.put("乙方地址", "");
        values.put("金额", "350.00");
        ContractFill.Table table = new ContractFill.Table(List.of("序号"), java.util.Arrays.asList((String) null), List.of(List.of("1")),
                List.of("合计"));
        return new ContractSources.Draft(ContractSource.PURCHASE_ORDER, 11L, "CG202611280001", 1L, 4L, "示例面料厂",
                new BigDecimal("350.00"), values, table, problems);
    }

    private static ContractPreviewReq req() {
        ContractPreviewReq r = new ContractPreviewReq();
        r.setSourceType(ContractSource.PURCHASE_ORDER);
        r.setSourceId(11L);
        r.setTemplateId(2L);
        return r;
    }
}
