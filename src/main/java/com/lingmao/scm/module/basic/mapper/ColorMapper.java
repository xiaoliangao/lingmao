package com.lingmao.scm.module.basic.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.lingmao.scm.module.basic.entity.Color;
import com.lingmao.scm.module.basic.dto.ColorOption;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface ColorMapper extends BaseMapper<Color> {
    /** 全公司最近使用的颜色；按单头创建时间统计，样衣改名、补颜色不重置时间。 */
    @Select("""
            SELECT c.id, c.code, c.name, c.hex
            FROM bas_color c
            JOIN (
                SELECT color_id, MAX(used_at) AS used_at FROM (
                    SELECT sc.color_id, s.create_time AS used_at
                    FROM dev_sample_color sc JOIN dev_sample s ON s.id=sc.sample_id
                    UNION ALL
                    SELECT sc.color_id, s.create_time AS used_at
                    FROM sty_style_color sc JOIN sty_style s ON s.id=sc.style_id
                ) uses GROUP BY color_id
            ) recent ON recent.color_id=c.id
            WHERE c.status=1
            ORDER BY recent.used_at DESC, c.id
            LIMIT #{limit}
            """)
    List<ColorOption> selectRecent(@Param("limit") int limit);
}
