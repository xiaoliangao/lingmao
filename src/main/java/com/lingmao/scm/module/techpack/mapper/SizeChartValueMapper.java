package com.lingmao.scm.module.techpack.mapper;

import com.lingmao.scm.module.techpack.entity.SizeChartValue;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

/** 尺寸表的格子（主键是 row_id + size_code，不走 BaseMapper） */
@Mapper
public interface SizeChartValueMapper {

    @Select("""
            <script>
            SELECT row_id, size_code, value, na, split_before FROM tp_size_chart_value
            WHERE row_id IN <foreach collection="rowIds" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>""")
    List<SizeChartValue> selectByRows(@Param("rowIds") Collection<Long> rowIds);

    @Insert("""
            <script>
            INSERT INTO tp_size_chart_value (row_id, size_code, value, na, split_before) VALUES
            <foreach collection="values" item="v" separator=",">(#{v.rowId}, #{v.sizeCode}, #{v.value}, #{v.na}, #{v.splitBefore})</foreach>
            </script>""")
    int insertAll(@Param("values") Collection<SizeChartValue> values);

    @Delete("DELETE FROM tp_size_chart_value WHERE row_id IN (SELECT id FROM tp_size_chart_row WHERE tech_pack_id = #{packId})")
    int deleteByPack(@Param("packId") long packId);
}
