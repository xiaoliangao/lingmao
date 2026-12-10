package com.lingmao.scm.module.techpack.mapper;

import com.lingmao.scm.module.techpack.entity.CraftText;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

/** 资料包工艺说明的段落（主键是 tech_pack_id + section，不走 BaseMapper） */
@Mapper
public interface CraftTextMapper {

    @Select("SELECT tech_pack_id, section, content, is_standard AS standard FROM tp_craft_text WHERE tech_pack_id = #{packId}")
    List<CraftText> selectByPack(@Param("packId") long packId);

    @Insert("""
            <script>
            INSERT INTO tp_craft_text (tech_pack_id, section, content, is_standard) VALUES
            <foreach collection="texts" item="t" separator=",">(#{t.techPackId}, #{t.section}, #{t.content}, #{t.standard})</foreach>
            </script>""")
    int insertAll(@Param("texts") Collection<CraftText> texts);

    @Delete("DELETE FROM tp_craft_text WHERE tech_pack_id = #{packId}")
    int deleteByPack(@Param("packId") long packId);
}
