package com.lingmao.scm.module.contract.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.lingmao.scm.module.contract.entity.ContractTemplate;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ContractTemplateMapper extends BaseMapper<ContractTemplate> {

    /** 出新版本前锁住模板：两个人同时更新，版本号不重 */
    @Select("SELECT * FROM ctr_template WHERE id = #{id} FOR UPDATE")
    ContractTemplate selectForUpdate(@Param("id") long id);
}
