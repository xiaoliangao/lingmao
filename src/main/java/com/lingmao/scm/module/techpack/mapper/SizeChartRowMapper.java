package com.lingmao.scm.module.techpack.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.lingmao.scm.module.techpack.dto.SizePartOption;
import com.lingmao.scm.module.techpack.entity.SizeChartRow;
import com.lingmao.scm.security.LineScope;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

/** 尺寸表的部位（resources/mapper/techpack/SizeChartRowMapper.xml 里是两个查询） */
@Mapper
public interface SizeChartRowMapper extends BaseMapper<SizeChartRow> {

    /**
     * 加部位的下拉（RFC 033 §4.4）：所有资料包尺寸表里用过的部位，按名字聚合，用过的款数倒排，最多 50 个；
     * 测量方法、公差取最近一次（资料包更新时间最新的）。keyword 是 Keywords.contains 处理过的 ILIKE 串，null = 不筛
     */
    List<SizePartOption> selectParts(@Param("keyword") String keyword);

    /** 款式的品类（只读 sty_style，架构 §3.2 规则 4）；没有是 null */
    @Select("SELECT category_id FROM sty_style WHERE id = #{styleId}")
    Long selectStyleCategory(@Param("styleId") long styleId);

    /**
     * 同品类上一款（RFC 033 §4.4）：款式的品类在 categoryIds 里、不是 styleId 这一款、存过尺寸表的资料包里，更新时间最新的那一版的 id；
     * 没有是 null。品类线照登录的人
     */
    Long selectLatestPackWithRows(@Param("styleId") long styleId, @Param("categoryIds") Collection<Long> categoryIds,
                                  @Param("lines") LineScope lines);
}
