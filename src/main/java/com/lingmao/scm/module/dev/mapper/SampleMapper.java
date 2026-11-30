package com.lingmao.scm.module.dev.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.lingmao.scm.module.dev.dto.SampleQuery;
import com.lingmao.scm.module.dev.dto.SampleRowVO;
import com.lingmao.scm.module.dev.dto.SampleStyleVO;
import com.lingmao.scm.module.dev.entity.Sample;
import com.lingmao.scm.security.DataScope;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface SampleMapper extends BaseMapper<Sample> {

    /** 列表：带品类、设计师、版师、打样工厂的名字和转出了几个款；数据范围"本人"看自己建的、自己是设计师的 */
    IPage<SampleRowVO> selectRowPage(IPage<SampleRowVO> page, @Param("q") SampleQuery query, @Param("scope") DataScope scope);

    /** 一行（详情用，同列表的列） */
    SampleRowVO selectRow(@Param("id") long id);

    /** 这个样衣转出的款式，先转的在前 */
    List<SampleStyleVO> selectStyles(@Param("sampleId") long sampleId);

    @Select("SELECT * FROM dev_sample WHERE id = #{id} FOR UPDATE")
    Sample lockById(@Param("id") long id);
}
