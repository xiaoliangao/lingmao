package com.lingmao.scm.module.dev.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.lingmao.scm.module.dev.dto.SampleColorVO;
import com.lingmao.scm.module.dev.entity.SampleColor;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface SampleColorMapper extends BaseMapper<SampleColor> {

    @Select("""
            SELECT sc.color_id, c.code, c.name, c.status
            FROM dev_sample_color sc JOIN bas_color c ON c.id = sc.color_id
            WHERE sc.sample_id = #{sampleId} ORDER BY sc.seq
            """)
    List<SampleColorVO> selectBySample(@Param("sampleId") long sampleId);

    @Delete("DELETE FROM dev_sample_color WHERE sample_id = #{sampleId}")
    int deleteBySample(@Param("sampleId") long sampleId);
}
