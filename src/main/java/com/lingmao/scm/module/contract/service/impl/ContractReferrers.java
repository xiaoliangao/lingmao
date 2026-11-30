package com.lingmao.scm.module.contract.service.impl;

import com.lingmao.scm.module.biz.dto.DocRef;
import com.lingmao.scm.module.biz.dto.StatusLabels;
import com.lingmao.scm.module.biz.dto.StatusTone;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.service.ReferrerProvider;
import com.lingmao.scm.module.contract.entity.Contract;
import com.lingmao.scm.module.contract.entity.ContractSource;
import com.lingmao.scm.module.contract.entity.ContractStatus;
import com.lingmao.scm.module.contract.mapper.ContractMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 合同怎么出现在别处（RFC 020 §5）：采购单、生产单有没作废的合同时不能反审核（提示里列出合同号），"下游单据"里也看得到
 */
@Component
@RequiredArgsConstructor
class ContractReferrers implements ReferrerProvider {

    static final StatusLabels<ContractStatus> STATUS = StatusLabels.of(ContractStatus.class)
            .with(ContractStatus.WAIT_SIGN, "待签回", StatusTone.PENDING)
            .with(ContractStatus.SIGNED, "已签回", StatusTone.DONE)
            .with(ContractStatus.VOIDED, "已作废", StatusTone.VOID);

    private final ContractMapper contractMapper;

    @Override
    public List<DocRef> referrers(BizType type, long id) {
        ContractSource source = ContractSource.of(type);
        if (source == null) {
            return List.of();
        }
        Contract live = contractMapper.selectLiveBySource(source.name(), id);
        return live == null ? List.of() : List.of(ref(live));
    }

    @Override
    public Map<Long, DocRef> describe(BizType type, Collection<Long> ids) {
        if (type != BizType.CONTRACT || ids.isEmpty()) {
            return Map.of();
        }
        return contractMapper.selectByIdList(ids).stream().collect(Collectors.toMap(Contract::getId, ContractReferrers::ref));
    }

    private static DocRef ref(Contract c) {
        return DocRef.of(BizType.CONTRACT, c.getId(), c.getNo(), c.getStatus(), STATUS, c.getCreateBy());
    }
}
