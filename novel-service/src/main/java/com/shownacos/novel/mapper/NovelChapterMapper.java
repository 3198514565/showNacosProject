package com.shownacos.novel.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.shownacos.novel.entity.NovelChapter;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface NovelChapterMapper extends BaseMapper<NovelChapter> {

    @Select("SELECT COALESCE(SUM(word_count), 0) FROM t_novel_chapter WHERE novel_id = #{novelId}")
    long sumWordCount(@Param("novelId") Long novelId);
}
