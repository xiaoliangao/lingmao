package com.lingmao.scm.module.production.service.impl;

import com.lingmao.scm.common.doc.DocStatus;
import com.lingmao.scm.module.biz.dto.AttachmentReq;
import com.lingmao.scm.module.biz.entity.Attachment;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.service.AttachmentService;
import com.lingmao.scm.module.biz.service.DocLogService;
import com.lingmao.scm.module.production.dto.NodeReportReq;
import com.lingmao.scm.module.production.dto.NodeReportResult;
import com.lingmao.scm.module.production.entity.NodeReport;
import com.lingmao.scm.module.production.entity.NodeReportAction;
import com.lingmao.scm.module.production.entity.ProductionNode;
import com.lingmao.scm.module.production.entity.ProductionOrder;
import com.lingmao.scm.module.production.mapper.NodeReportMapper;
import com.lingmao.scm.module.production.mapper.ProductionNodeMapper;
import com.lingmao.scm.module.production.mapper.ProductionOrderMapper;
import com.lingmao.scm.module.system.service.UserService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProductionNodeServiceImplTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-05T02:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private static final LocalDate TODAY = LocalDate.now(CLOCK);

    @Mock
    private ProductionNodeMapper nodeMapper;
    @Mock
    private ProductionOrderMapper prdMapper;
    @Mock
    private NodeReportMapper reportMapper;
    @Mock
    private ProductionSupport support;
    @Mock
    private AttachmentService attachmentService;
    @Mock
    private DocLogService docLogService;
    @Mock
    private UserService userService;
    @Mock
    private ProductionCuts cuts;

    /** 补照片、备注或数量仍新增报工，但不把已按时完成的节点改成今天完成、显示延期。 */
    @Test
    void report_finishedWithoutDate_preservesFinishAndAppendsReport() {
        LocalDate originalFinish = TODAY.minusDays(4);
        ProductionNode node = givenNode(TODAY.minusDays(6), originalFinish);
        NodeReportReq req = finishReq();
        req.setDoneQty(55);
        req.setRemark("补照片和备注");
        AttachmentReq photo = new AttachmentReq();
        photo.setUrl("/files/report-test.jpg");
        photo.setName("完成照片.jpg");
        req.setPhotos(List.of(photo));

        NodeReportResult result = service().report(3L, 31L, req);

        ProductionNode saved = savedNode(node);
        assertThat(saved.getActualStart()).isEqualTo(node.getActualStart());
        assertThat(saved.getActualFinish()).isEqualTo(originalFinish);
        assertThat(saved.getDoneQty()).isEqualTo(55);
        assertThat(saved.getRemark()).isEqualTo("补照片和备注");
        assertThat(saved.getLastReportTime()).isEqualTo(OffsetDateTime.now(CLOCK));
        assertThat(ProductionRules.nodeState(saved, TODAY)).isEqualTo("DONE");
        assertThat(ProductionRules.lateDays(saved, TODAY)).isNull();
        ProductionNode next = new ProductionNode();
        next.setNodeName("包装");
        assertThat(ProductionRules.currentNodeName(List.of(saved, next))).isEqualTo("包装");

        NodeReport report = savedReport();
        assertThat(report.getActualStart()).isEqualTo(node.getActualStart());
        assertThat(report.getActualFinish()).isEqualTo(originalFinish);
        assertThat(report.getDoneQty()).isEqualTo(55);
        assertThat(report.getRemark()).isEqualTo("补照片和备注");
        verify(attachmentService).replace(BizType.PRODUCTION_NODE_REPORT, 77L, Attachment.IMAGE, req.getPhotos());
        verify(support).refreshStatus(any(), eq("report"), eq("车缝完成 55 件，照片 1 张"));
        assertThat(result).isEqualTo(new NodeReportResult(null, "RUNNING"));
    }

    /** 用户明确改完成日期时，节点和报工都用新日期，延期也随之重算。 */
    @Test
    void report_finishedWithDate_usesRequestedFinish() {
        ProductionNode node = givenNode(TODAY.minusDays(6), TODAY.minusDays(4));
        LocalDate newFinish = TODAY.minusDays(1);
        NodeReportReq req = finishReq();
        req.setActualFinish(newFinish);

        service().report(3L, 31L, req);

        ProductionNode saved = savedNode(node);
        assertThat(saved.getActualStart()).isEqualTo(node.getActualStart());
        assertThat(saved.getActualFinish()).isEqualTo(newFinish);
        assertThat(saved.getDoneQty()).isNull(); // 未填数量仍交给 updateById 保留原值。
        assertThat(ProductionRules.nodeState(saved, TODAY)).isEqualTo("LATE");
        assertThat(ProductionRules.lateDays(saved, TODAY)).isEqualTo(2);
        assertThat(savedReport().getActualFinish()).isEqualTo(newFinish);
    }

    /** 首次报完成既没有原日期、也没指定日期时，仍按今天记；没报过开始则用完成日期。 */
    @Test
    void report_firstFinishWithoutDate_defaultsToToday() {
        ProductionNode node = givenNode(null, null);

        service().report(3L, 31L, finishReq());

        ProductionNode saved = savedNode(node);
        assertThat(saved.getActualStart()).isEqualTo(TODAY);
        assertThat(saved.getActualFinish()).isEqualTo(TODAY);
        NodeReport report = savedReport();
        assertThat(report.getActualStart()).isEqualTo(TODAY);
        assertThat(report.getActualFinish()).isEqualTo(TODAY);
    }

    private ProductionNodeServiceImpl service() {
        return new ProductionNodeServiceImpl(nodeMapper, prdMapper, reportMapper, support, attachmentService,
                docLogService, userService, CLOCK, cuts);
    }

    private ProductionNode givenNode(LocalDate actualStart, LocalDate actualFinish) {
        ProductionOrder order = new ProductionOrder();
        order.setId(3L);
        order.setStatus(DocStatus.RUNNING);
        ProductionNode node = new ProductionNode();
        node.setId(31L);
        node.setPrdOrderId(3L);
        node.setSeq(2);
        node.setNodeCode("SEW");
        node.setNodeName("车缝");
        node.setPlanFinish(TODAY.minusDays(3));
        node.setActualStart(actualStart);
        node.setActualFinish(actualFinish);
        node.setDoneQty(50);
        when(support.lock(3L)).thenReturn(order);
        when(support.today()).thenReturn(TODAY);
        when(nodeMapper.selectById(31L)).thenReturn(node);
        when(nodeMapper.selectByOrder(3L)).thenReturn(List.of(node));
        when(support.refreshStatus(same(order), eq("report"), anyString())).thenReturn(DocStatus.RUNNING);
        when(reportMapper.insert(any(NodeReport.class))).thenAnswer(inv -> {
            inv.<NodeReport>getArgument(0).setId(77L);
            return 1;
        });
        return node;
    }

    private static NodeReportReq finishReq() {
        NodeReportReq req = new NodeReportReq();
        req.setAction(NodeReportAction.FINISH);
        return req;
    }

    private ProductionNode savedNode(ProductionNode original) {
        ArgumentCaptor<ProductionNode> saved = ArgumentCaptor.forClass(ProductionNode.class);
        verify(nodeMapper).updateById(saved.capture());
        assertThat(saved.getValue().getId()).isEqualTo(original.getId());
        // 计划日期本次不更新，补回原计划后验证节点展示状态。
        saved.getValue().setPlanFinish(original.getPlanFinish());
        return saved.getValue();
    }

    private NodeReport savedReport() {
        ArgumentCaptor<NodeReport> saved = ArgumentCaptor.forClass(NodeReport.class);
        verify(reportMapper).insert(saved.capture());
        assertThat(saved.getValue().getNodeId()).isEqualTo(31L);
        assertThat(saved.getValue().getPrdOrderId()).isEqualTo(3L);
        assertThat(saved.getValue().getAction()).isEqualTo(NodeReportAction.FINISH);
        return saved.getValue();
    }
}
