package com.lingmao.scm.module.contract.service.impl;

import com.lingmao.scm.IntegrationTest;
import com.lingmao.scm.TestColors;
import com.lingmao.scm.TestIdentity;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.exception.ErrorCodes;
import com.lingmao.scm.module.biz.dto.AttachmentReq;
import com.lingmao.scm.module.biz.dto.DocActionReq;
import com.lingmao.scm.module.biz.dto.DocRef;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.service.ReferenceService;
import com.lingmao.scm.module.contract.dto.ContractCreatedVO;
import com.lingmao.scm.module.contract.dto.ContractDetailVO;
import com.lingmao.scm.module.contract.dto.ContractPreviewReq;
import com.lingmao.scm.module.contract.dto.ContractPreviewVO;
import com.lingmao.scm.module.contract.dto.ContractQuery;
import com.lingmao.scm.module.contract.dto.ContractRowVO;
import com.lingmao.scm.module.contract.dto.ContractSignReq;
import com.lingmao.scm.module.contract.dto.TemplateUploadVO;
import com.lingmao.scm.module.contract.entity.ContractKind;
import com.lingmao.scm.module.contract.entity.ContractSource;
import com.lingmao.scm.module.contract.entity.ContractStatus;
import com.lingmao.scm.module.contract.service.ContractService;
import com.lingmao.scm.module.contract.service.ContractTemplateService;
import com.lingmao.scm.module.production.service.ProductionOrderService;
import com.lingmao.scm.module.system.service.FileService;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 合同在真库上（RFC 020）：模板导入、从已审核的外发加工单生成（Excel 里占位符换了、明细展开成颜色 × 尺码）、
 * 部分唯一索引（一张单两份有效合同）、合同拦住生产单反审核（1005）、签回、作废后重出、出过合同的模板删不掉
 */
@IntegrationTest
class ContractIT {

    private static final List<String> PERMS = List.of("contract:contract:list", "contract:contract:edit", "contract:template:edit",
            "production:order:list", "production:order:audit", "production:price:query", "data:all");

    @Autowired
    private ContractTemplateService templateService;
    @Autowired
    private ContractService contractService;
    @Autowired
    private ProductionOrderService productionOrderService;
    @Autowired
    private ReferenceService referenceService;
    @Autowired
    private FileService fileService;
    @Autowired
    private JdbcTemplate jdbc;

    @AfterEach
    void logout() {
        TestIdentity.clear();
    }

    @Test
    void importGenerateSignVoid() throws Exception {
        Fixture f = fixture();
        TemplateUploadVO tpl = templateService.create(xlsx("加工合同 {{合同编号}}", "甲方：{{甲方}}　乙方：{{乙方}}（{{乙方信用代码}}）",
                "款号：{{款号}} {{款式名称}}，单价 {{加工单价}}", "{{明细}}", "合计金额：{{金额}}（{{金额大写}}）", "乙方地址：{{乙方地址}}"),
                ContractKind.PRODUCTION, "IT 加工合同" + f.tag, null);
        assertThat(tpl.versionNo()).isEqualTo(1);

        // 预览：能生成，没填地址进待手填
        ContractPreviewReq req = new ContractPreviewReq();
        req.setSourceType(ContractSource.PRODUCTION_ORDER);
        req.setSourceId(f.prdOrder);
        req.setTemplateId(tpl.id());
        ContractPreviewVO pre = contractService.preview(req);
        assertThat(pre.getProblems()).isEmpty();
        assertThat(pre.getMissing()).containsExactly("乙方地址");
        assertThat(pre.getAmount()).isEqualByComparingTo("190");
        assertThat(pre.getDetail().headers()).containsExactly("颜色", "M", "L", "合计");

        // 生成：Excel 里占位符都换了，明细是颜色 × 尺码
        ContractCreatedVO created = contractService.create(req);
        assertThat(created.no()).startsWith("HT");
        ContractDetailVO d = contractService.detail(created.id());
        ContractQuery list = new ContractQuery();
        list.setKeyword(created.no());
        assertThat(contractService.page(list).getList()).singleElement().satisfies(row -> {
            assertThat(row.getVersion()).isEqualTo(d.getVersion()).isZero();
            assertThat(row.getFileUrl()).isEqualTo(d.getFileUrl()).contains("?e=", "&s=");
            assertThat(row.getFileName()).isEqualTo(d.getFileName());
        });
        assertThat(d.getStatus()).isEqualTo(ContractStatus.WAIT_SIGN);
        assertThat(d.getValues()).containsEntry("乙方", "IT 合同制衣" + f.tag + "厂").containsEntry("加工单价", "38.00");
        String fileUrl = jdbc.queryForObject("SELECT file_url FROM ctr_contract WHERE id = ?", String.class, created.id());
        List<List<String>> rows = ContractExcel.dump(Files.readAllBytes(fileService.localPath(fileUrl).orElseThrow()));
        assertThat(rows.get(0)).containsExactly("加工合同 " + created.no());
        assertThat(rows.get(2)).containsExactly("款号：ITCT" + f.tag + " IT 合同款，单价 38.00");
        assertThat(rows.get(3)).containsExactly("颜色", "M", "L", "合计");
        assertThat(rows.get(4)).containsExactly("IT 合同色" + f.tag, "3", "2", "5");
        assertThat(rows.get(5)).containsExactly("合计", "3", "2", "5");
        assertThat(rows.get(6)).containsExactly("合计金额：190.00（壹佰玖拾元整）");

        // 一张单只能有一份有效合同：再生成被拦；绕过 Service 直插撞唯一索引
        assertThatThrownBy(() -> contractService.create(req)).hasMessageContaining("已经有一份有效合同 " + created.no());
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO ctr_contract (no, company_id, source_type, source_id, source_no, supplier_id, template_version_id,
                                          sign_date, amount, file_url, fill_values)
                SELECT no || 'X', company_id, source_type, source_id, source_no, supplier_id, template_version_id, sign_date, amount,
                       file_url, fill_values FROM ctr_contract WHERE id = ?""", created.id())).isInstanceOf(DuplicateKeyException.class);

        // 合同拦住生产单反审核
        assertThat(referenceService.referrers(BizType.PRODUCTION_ORDER, f.prdOrder)).extracting(DocRef::no).containsExactly(created.no());
        int prdVersion = jdbc.queryForObject("SELECT version FROM prd_order WHERE id = ?", Integer.class, f.prdOrder);
        assertThatThrownBy(() -> TestIdentity.asAuditor(jdbc, () -> productionOrderService.act(f.prdOrder, "unaudit",
                new DocActionReq(prdVersion, null))))
                .isInstanceOf(BizException.class).extracting(e -> ((BizException) e).getCode()).isEqualTo(ErrorCodes.HAS_DOWNSTREAM);

        // 签回
        AttachmentReq signed = new AttachmentReq();
        signed.setUrl(fileUrl);
        signed.setName("签回.xlsx");
        ContractSignReq sign = new ContractSignReq();
        sign.setVersion(d.getVersion());
        sign.setFiles(List.of(signed));
        int v = contractService.sign(created.id(), sign);
        assertThat(contractService.page(list).getList()).extracting(ContractRowVO::getVersion).containsExactly(v);
        ContractDetailVO signedVo = contractService.detail(created.id());
        assertThat(signedVo.getStatus()).isEqualTo(ContractStatus.SIGNED);
        assertThat(signedVo.getSignedDate()).isNotNull();
        assertThat(signedVo.getSignedFiles()).hasSize(1);

        // 作废后能重出；出过合同的模板删不掉
        contractService.voidContract(created.id(), new DocActionReq(v, "数量改了要重出"));
        assertThat(referenceService.referrers(BizType.PRODUCTION_ORDER, f.prdOrder)).isEmpty();
        ContractCreatedVO again = contractService.create(req);
        assertThat(contractService.ofSource(ContractSource.PRODUCTION_ORDER, f.prdOrder)).extracting(ContractRowVO::getNo, ContractRowVO::getStatus)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(again.no(), ContractStatus.WAIT_SIGN),
                        org.assertj.core.groups.Tuple.tuple(created.no(), ContractStatus.VOIDED));
        assertThatThrownBy(() -> templateService.delete(tpl.id()))
                .isInstanceOf(BizException.class).extracting(e -> ((BizException) e).getCode()).isEqualTo(ErrorCodes.HAS_DOWNSTREAM);

        // 更新出 V2：V1 停用，之前的合同还指着 V1
        TemplateUploadVO v2 = templateService.newVersion(tpl.id(), xlsx("新版 {{合同编号}}"), "改了抬头");
        assertThat(v2.versionNo()).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT version_no FROM ctr_template_version WHERE template_id = ? AND status = 1", Integer.class, tpl.id()))
                .containsExactly(2);
        assertThat(contractService.detail(again.id()).getTemplateVersionNo()).isEqualTo(1);
    }

    record Fixture(String tag, long company, long user, long factory, long prdOrder) {
    }

    /** 主体、用户、加工厂（有信用代码，没填地址）、一个款（一个颜色两个尺码）、一张已审核的外发加工单（M 3 件、L 2 件 × 38） */
    private Fixture fixture() {
        String s = String.valueOf(ThreadLocalRandom.current().nextInt(100_000, 1_000_000));
        long company = jdbc.queryForObject("INSERT INTO bas_company (code, name, short_name, credit_code) VALUES (?, ?, ?, ?) RETURNING id",
                Long.class, "C" + s.substring(1), "IT 合同主体" + s, "IT 合同主体" + s, "91330000MA00000000");
        long user = jdbc.queryForObject(
                "INSERT INTO sys_user (username, password, nickname, default_company_id) VALUES (?, 'x', ?, ?) RETURNING id",
                Long.class, "it-ctr-" + s, "IT 合同" + s, company);
        long factory = jdbc.queryForObject("""
                INSERT INTO sup_supplier (code, name, short_name, status, settle_method, tax_pct, credit_code, credit_days)
                VALUES (?, ?, ?, 'ACTIVE', 'MONTHLY', 3, '91330000MA11111111', 30) RETURNING id""",
                Long.class, "ITCF" + s, "IT 合同制衣" + s + "厂", "IT 合同制衣" + s);
        long color = TestColors.insert(jdbc, "IT 合同色" + s);
        long sizeGroup = jdbc.queryForObject("INSERT INTO bas_size_group (name, base_size) VALUES (?, 'M') RETURNING id",
                Long.class, "IT 合同尺码" + s);
        jdbc.update("INSERT INTO bas_size_group_item (size_group_id, seq, size_code) VALUES (?, 1, 'M'), (?, 2, 'L')", sizeGroup, sizeGroup);
        long category = jdbc.queryForObject("INSERT INTO bas_category (name, level) VALUES (?, 1) RETURNING id", Long.class, "IT 合同品类" + s);
        long style = jdbc.queryForObject("""
                INSERT INTO sty_style (code, name, style_class, brand, category_id, year, season, source, size_group_id, status)
                VALUES (?, 'IT 合同款', 'FS', 'IT', ?, 2026, 'AUTUMN', 'OWN', ?, 'ENABLED') RETURNING id""",
                Long.class, "ITCT" + s, category, sizeGroup);
        jdbc.update("INSERT INTO sty_style_color (style_id, color_id, seq) VALUES (?, ?, 1)", style, color);
        long skuM = jdbc.queryForObject("INSERT INTO sty_style_sku (style_id, code, color_id, size_code) VALUES (?, ?, ?, 'M') RETURNING id",
                Long.class, style, "ITCT" + s + "-A-M", color);
        long skuL = jdbc.queryForObject("INSERT INTO sty_style_sku (style_id, code, color_id, size_code) VALUES (?, ?, ?, 'L') RETURNING id",
                Long.class, style, "ITCT" + s + "-A-L", color);
        long order = jdbc.queryForObject("""
                INSERT INTO ord_order (no, company_id, order_type, order_date, required_date, sales_id, merch_id, status)
                VALUES (?, ?, 'STOCK', current_date, current_date + 60, ?, ?, 'APPROVED') RETURNING id""",
                Long.class, "DDCT" + s, company, user, user);
        long itemM = jdbc.queryForObject("INSERT INTO ord_order_item (order_id, seq, style_id, style_sku_id, qty) VALUES (?, 1, ?, ?, 3) RETURNING id",
                Long.class, order, style, skuM);
        long itemL = jdbc.queryForObject("INSERT INTO ord_order_item (order_id, seq, style_id, style_sku_id, qty) VALUES (?, 2, ?, ?, 2) RETURNING id",
                Long.class, order, style, skuL);
        long pack = jdbc.queryForObject(
                "INSERT INTO tp_tech_pack (style_id, stage, version, status) VALUES (?, 'PROD', 1, 'EFFECTIVE') RETURNING id", Long.class, style);
        long prd = jdbc.queryForObject("""
                INSERT INTO prd_order (no, company_id, kind, factory_id, process_mode, order_id, style_id, tech_pack_id, order_date, due_date,
                                       unit_price, tax_pct, total_qty, total_amount, merch_id, settle_method, status, create_by)
                VALUES (?, ?, 'OUTSOURCE', ?, 'CMT', ?, ?, ?, current_date, current_date + 30, 38, 3, 5, 190, ?, 'MONTHLY', 'APPROVED', ?)
                RETURNING id""", Long.class, "JGCT" + s, company, factory, order, style, pack, user, user);
        jdbc.update("INSERT INTO prd_order_item (prd_order_id, seq, order_item_id, style_sku_id, qty) VALUES (?, 1, ?, ?, 3), (?, 2, ?, ?, 2)",
                prd, itemM, skuM, prd, itemL, skuL);
        TestIdentity.grant(jdbc, user, PERMS);
        TestIdentity.login(user, PERMS);
        TestIdentity.company(company);
        return new Fixture(s, company, user, factory, prd);
    }

    private static MockMultipartFile xlsx(String... cells) throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("合同");
            for (int i = 0; i < cells.length; i++) {
                sheet.createRow(i).createCell(0).setCellValue(cells[i]);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            return new MockMultipartFile("file", "加工合同.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    out.toByteArray());
        }
    }
}
