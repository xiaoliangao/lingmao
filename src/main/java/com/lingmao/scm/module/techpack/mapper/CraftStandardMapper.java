package com.lingmao.scm.module.techpack.mapper;

import com.lingmao.scm.module.techpack.entity.CraftStandardText;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.OffsetDateTime;
import java.util.List;

/** 工艺单的公司标准（tp_craft_standard，一段一行） */
@Mapper
public interface CraftStandardMapper {

    @Select("SELECT section, content, update_by, update_time FROM tp_craft_standard")
    List<CraftStandardText> selectAll();

    /** 存一段：有就改，没有就加 */
    @Insert("""
            INSERT INTO tp_craft_standard (section, content, update_by, update_time)
            VALUES (#{section}, #{content}, #{by}, #{time})
            ON CONFLICT (section) DO UPDATE SET content = EXCLUDED.content, update_by = EXCLUDED.update_by,
                                                update_time = EXCLUDED.update_time""")
    int upsert(@Param("section") String section, @Param("content") String content, @Param("by") Long by,
               @Param("time") OffsetDateTime time);
}
