package com.lingmao.scm.module.dev.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.lingmao.scm.module.dev.dto.SampleColorAlias;
import com.lingmao.scm.module.dev.dto.SampleColorInput;
import com.lingmao.scm.module.dev.dto.SampleColorVO;
import com.lingmao.scm.module.dev.entity.SampleColor;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface SampleColorMapper extends BaseMapper<SampleColor> {

    @Select("""
            <script>
            SELECT sc.sample_id, sc.color_id, c.code, coalesce(sc.name, c.name) AS name,
                   c.status, sc.name AS custom_name, c.name AS base_name, c.hex
            FROM dev_sample_color sc JOIN bas_color c ON c.id = sc.color_id
            WHERE sc.sample_id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            ORDER BY sc.sample_id, sc.seq
            </script>
            """)
    List<SampleColorVO> bySamples(@Param("ids") List<Long> ids);

    default List<SampleColorVO> selectBySample(long sampleId) {
        return bySamples(List.of(sampleId));
    }

    @Select("""
            SELECT sc.name FROM dev_sample_color sc
            WHERE sc.color_id = #{colorId} AND sc.name IS NOT NULL
            GROUP BY sc.name ORDER BY max(sc.name_used_at) DESC, sc.name LIMIT 10
            """)
    List<String> recentNames(@Param("colorId") long colorId);

    /** 所有样衣上起过的名字（只要启用的颜色），最近起的在前；选颜色时按名字搜用 */
    @Select("""
            SELECT sc.color_id, sc.name FROM dev_sample_color sc JOIN bas_color c ON c.id = sc.color_id
            WHERE sc.name IS NOT NULL AND c.status = 1
            GROUP BY sc.color_id, sc.name ORDER BY max(sc.name_used_at) DESC, sc.name LIMIT 2000
            """)
    List<SampleColorAlias> aliases();

    @Insert("""
            <script>
            INSERT INTO dev_sample_color(sample_id, color_id, seq, name) VALUES
            <foreach collection="colors" item="color" index="index" separator=",">
                (#{sampleId}, #{color.colorId}, #{index}::integer + 1, #{color.name})
            </foreach>
            ON CONFLICT (sample_id, color_id) DO UPDATE SET seq = excluded.seq, name = excluded.name,
                name_used_at = CASE WHEN dev_sample_color.name IS DISTINCT FROM excluded.name THEN now() ELSE dev_sample_color.name_used_at END
            </script>
            """)
    void saveColors(@Param("sampleId") long sampleId, @Param("colors") List<SampleColorInput> colors);

    @Delete("DELETE FROM dev_sample_color WHERE sample_id = #{sampleId}")
    int deleteBySample(@Param("sampleId") long sampleId);
}
