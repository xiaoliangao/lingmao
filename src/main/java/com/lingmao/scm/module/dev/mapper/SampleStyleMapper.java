package com.lingmao.scm.module.dev.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.lingmao.scm.module.dev.entity.SampleStyle;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SampleStyleMapper extends BaseMapper<SampleStyle> {

    @Select("SELECT count(*) FROM dev_sample_style WHERE sample_id = #{sampleId}")
    int countBySample(@Param("sampleId") long sampleId);
}
