package com.lingmao.scm.module.contract.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.lingmao.scm.module.contract.entity.ContractTemplateVersion;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Collection;
import java.util.List;
import java.util.Map;

@Mapper
public interface ContractTemplateVersionMapper extends BaseMapper<ContractTemplateVersion> {

    /** 在用的那一版；没有返回 null */
    @Select("SELECT * FROM ctr_template_version WHERE template_id = #{templateId} AND status = 1")
    @ResultMap("mybatis-plus_ContractTemplateVersion")
    ContractTemplateVersion selectLive(@Param("templateId") long templateId);

    @Select("SELECT COALESCE(MAX(version_no), 0) FROM ctr_template_version WHERE template_id = #{templateId}")
    int maxVersionNo(@Param("templateId") long templateId);

    @Update("UPDATE ctr_template_version SET status = 0 WHERE template_id = #{templateId} AND status = 1")
    int retire(@Param("templateId") long templateId);

    /** 每个版本出过几份合同（作废的也算）：version_id → 份数；没出过的不在里面 */
    @Select("""
            <script>
            SELECT template_version_id AS id, COUNT(*) AS n FROM ctr_contract
            WHERE template_version_id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            GROUP BY template_version_id
            </script>""")
    List<Map<String, Object>> countUsed(@Param("ids") Collection<Long> ids);
}
