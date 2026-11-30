package com.lingmao.scm.module.contract.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.lingmao.scm.module.contract.dto.ContractQuery;
import com.lingmao.scm.module.contract.dto.ContractRowVO;
import com.lingmao.scm.module.contract.entity.Contract;
import com.lingmao.scm.security.DataScope;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

@Mapper
public interface ContractMapper extends BaseMapper<Contract> {

    /** 列表：带供应商、主体、模板的名字；数据范围按生成人 */
    IPage<ContractRowVO> selectRowPage(IPage<ContractRowVO> page, @Param("q") ContractQuery query, @Param("scope") DataScope scope);

    /** 一张单据的合同（作废的也列），新的在前；不按数据范围（调用方先查过单据能不能看） */
    List<ContractRowVO> selectRowsBySource(@Param("sourceType") String sourceType, @Param("sourceId") long sourceId);

    /** 一行（详情用，带名字） */
    ContractRowVO selectRow(@Param("id") long id);

    /** 一张单据没作废的合同（最多一份，唯一索引管着）。@ResultMap 用实体的那份：fill_values（JSONB）才读得出来 */
    @Select("SELECT * FROM ctr_contract WHERE source_type = #{sourceType} AND source_id = #{sourceId} AND status <> 'VOIDED'")
    @ResultMap("mybatis-plus_Contract")
    Contract selectLiveBySource(@Param("sourceType") String sourceType, @Param("sourceId") long sourceId);

    @Select("""
            <script>
            SELECT * FROM ctr_contract WHERE id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>""")
    @ResultMap("mybatis-plus_Contract")
    List<Contract> selectByIdList(@Param("ids") Collection<Long> ids);

    /** 改状态前锁住 */
    @Select("SELECT * FROM ctr_contract WHERE id = #{id} FOR UPDATE")
    @ResultMap("mybatis-plus_Contract")
    Contract lockById(@Param("id") long id);
}
