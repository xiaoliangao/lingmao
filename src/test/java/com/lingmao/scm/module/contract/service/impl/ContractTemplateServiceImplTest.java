package com.lingmao.scm.module.contract.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.exception.ErrorCodes;
import com.lingmao.scm.common.file.FileUrlSigner;
import com.lingmao.scm.module.contract.entity.ContractKind;
import com.lingmao.scm.module.contract.entity.ContractTemplate;
import com.lingmao.scm.module.contract.entity.ContractTemplateVersion;
import com.lingmao.scm.module.contract.mapper.ContractMapper;
import com.lingmao.scm.module.contract.mapper.ContractTemplateMapper;
import com.lingmao.scm.module.contract.mapper.ContractTemplateVersionMapper;
import com.lingmao.scm.module.system.dto.FileVO;
import com.lingmao.scm.module.system.service.FileService;
import com.lingmao.scm.module.system.service.UserService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 合同模板（RFC 020 §2、PRD §6.11.1 验收 1、4） */
@ExtendWith(MockitoExtension.class)
class ContractTemplateServiceImplTest {

    @Mock
    private ContractTemplateMapper templateMapper;
    @Mock
    private ContractTemplateVersionMapper versionMapper;
    @Mock
    private ContractMapper contractMapper;
    @Mock
    private FileService fileService;
    @Mock
    private FileUrlSigner signer;
    @Mock
    private UserService userService;

    private ContractTemplateServiceImpl service;

    @BeforeAll
    static void tableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ContractTemplate.class);
    }

    @BeforeEach
    void setUp() {
        service = new ContractTemplateServiceImpl(templateMapper, versionMapper, contractMapper, fileService, signer, userService);
    }

    /** 规则：系统不认识的占位符（写错的、采购合同里写了只有加工合同才有的 {{款号}}）不让保存，列出是哪几个，文件也不存 */
    @Test
    void create_unknownPlaceholders_rejectedWithList() throws IOException {
        MockMultipartFile file = xlsx("乙方：{{乙方名称}}", "款号：{{款号}}", "{{乙方}}");

        BizException e = catchThrowableOfType(BizException.class, () -> service.create(file, ContractKind.PURCHASE, "物料采购合同", null));

        assertThat(e.getCode()).isEqualTo(ErrorCodes.BIZ_ERROR);
        assertThat(e.getMessage()).startsWith("不认识的占位符：乙方名称、款号");
        assertThat(e.getData()).isEqualTo(List.of("乙方名称", "款号"));
        verify(fileService, never()).save(anyString(), any());
        verify(templateMapper, never()).insert(any(ContractTemplate.class));
    }

    /** 规则：{{明细}} 只能有一个 */
    @Test
    void create_twoDetails_rejected() throws IOException {
        MockMultipartFile file = xlsx("{{明细}}", "{{明细}}");

        assertThat(catchThrowableOfType(BizException.class, () -> service.create(file, ContractKind.PRODUCTION, "加工合同", null)))
                .hasMessageContaining("{{明细}} 只能写一个");
    }

    /** 规则：更新出新版本——先停掉在用的，再插 V(最大 + 1)，记下这一版的占位符 */
    @Test
    void newVersion_retiresLiveThenInsertsNext() throws IOException {
        ContractTemplate t = new ContractTemplate();
        t.setId(5L);
        t.setKind(ContractKind.PRODUCTION);
        when(templateMapper.selectForUpdate(5L)).thenReturn(t);
        when(versionMapper.maxVersionNo(5L)).thenReturn(1);
        when(fileService.save(anyString(), any())).thenReturn(new FileVO("/files/a.xlsx?sig", null, "加工合同.xlsx", 10));
        when(signer.strip("/files/a.xlsx?sig")).thenReturn("/files/a.xlsx");

        var result = service.newVersion(5L, xlsx("乙方：{{乙方}}", "款号：{{款号}}", "{{明细}}"), "违约金改成每日 0.5%");

        assertThat(result.versionNo()).isEqualTo(2);
        ArgumentCaptor<ContractTemplateVersion> v = ArgumentCaptor.captor();
        var order = inOrder(versionMapper);
        order.verify(versionMapper).retire(5L);
        order.verify(versionMapper).insert(v.capture());
        assertThat(v.getValue().getVersionNo()).isEqualTo(2);
        assertThat(v.getValue().getStatus()).isEqualTo(1);
        assertThat(v.getValue().getFileUrl()).isEqualTo("/files/a.xlsx");
        assertThat(v.getValue().getPlaceholders()).containsExactly("乙方", "款号", "明细");
        assertThat(v.getValue().getRemark()).isEqualTo("违约金改成每日 0.5%");
    }

    private static MockMultipartFile xlsx(String... cells) throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("合同");
            for (int i = 0; i < cells.length; i++) {
                s.createRow(i).createCell(0).setCellValue(cells[i]);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            return new MockMultipartFile("file", "合同模板.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    out.toByteArray());
        }
    }
}
