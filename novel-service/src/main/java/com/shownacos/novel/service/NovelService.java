package com.shownacos.novel.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.entity.Novel;
import com.shownacos.novel.entity.NovelChapter;
import com.shownacos.novel.mapper.NovelChapterMapper;
import com.shownacos.novel.mapper.NovelMapper;
import com.shownacos.novel.vo.ChapterContentVO;
import com.shownacos.novel.vo.ChapterMetaVO;
import com.shownacos.novel.vo.NovelDetailVO;
import com.shownacos.novel.vo.NovelSummaryVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 书架查询、阅读与 TXT 导出。
 */
@Service
@RequiredArgsConstructor
public class NovelService {

    private final NovelMapper novelMapper;
    private final NovelChapterMapper chapterMapper;

    public List<NovelSummaryVO> list(String keyword) {
        LambdaQueryWrapper<Novel> wrapper = new LambdaQueryWrapper<Novel>()
                .orderByDesc(Novel::getUpdateTime)
                .orderByDesc(Novel::getId);
        if (keyword != null && !keyword.isBlank()) {
            String key = keyword.trim();
            wrapper.and(query -> query.like(Novel::getTitle, key).or().like(Novel::getAuthor, key));
        }
        return novelMapper.selectList(wrapper).stream().map(this::toSummary).toList();
    }

    public NovelDetailVO detail(Long id) {
        Novel novel = requireNovel(id);
        List<NovelChapter> chapters = chapterMapper.selectList(new LambdaQueryWrapper<NovelChapter>()
                .select(NovelChapter::getId, NovelChapter::getChapterIndex,
                        NovelChapter::getTitle, NovelChapter::getWordCount)
                .eq(NovelChapter::getNovelId, id)
                .orderByAsc(NovelChapter::getChapterIndex));

        NovelDetailVO vo = new NovelDetailVO();
        vo.setId(novel.getId());
        vo.setTitle(novel.getTitle());
        vo.setAuthor(novel.getAuthor());
        vo.setIntro(novel.getIntro());
        vo.setSourceUrl(novel.getSourceUrl());
        vo.setChapterCount(novel.getChapterCount());
        vo.setWordCount(novel.getWordCount());
        vo.setChapters(chapters.stream().map(this::toMeta).toList());
        return vo;
    }

    public ChapterContentVO chapter(Long novelId, Long chapterId) {
        requireNovel(novelId);
        NovelChapter chapter = chapterMapper.selectById(chapterId);
        if (chapter == null || !novelId.equals(chapter.getNovelId())) {
            throw new BusinessException(ResultCode.NOT_FOUND, "章节不存在");
        }

        List<NovelChapter> metas = chapterMapper.selectList(new LambdaQueryWrapper<NovelChapter>()
                .select(NovelChapter::getId, NovelChapter::getChapterIndex)
                .eq(NovelChapter::getNovelId, novelId)
                .orderByAsc(NovelChapter::getChapterIndex));

        int position = -1;
        for (int i = 0; i < metas.size(); i++) {
            if (metas.get(i).getId().equals(chapterId)) {
                position = i;
                break;
            }
        }

        ChapterContentVO vo = new ChapterContentVO();
        vo.setId(chapter.getId());
        vo.setNovelId(chapter.getNovelId());
        vo.setChapterIndex(chapter.getChapterIndex());
        vo.setTitle(chapter.getTitle());
        vo.setContent(chapter.getContent());
        vo.setWordCount(chapter.getWordCount());
        vo.setChapterCount(metas.size());
        if (position > 0) {
            vo.setPrevChapterId(metas.get(position - 1).getId());
        }
        if (position >= 0 && position < metas.size() - 1) {
            vo.setNextChapterId(metas.get(position + 1).getId());
        }
        return vo;
    }

    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        requireNovel(id);
        chapterMapper.delete(new LambdaQueryWrapper<NovelChapter>().eq(NovelChapter::getNovelId, id));
        novelMapper.deleteById(id);
    }

    /**
     * 生成 TXT 内容；chapterId 为空时导出整本。
     */
    public DownloadedTxt buildTxt(Long novelId, Long chapterId) {
        Novel novel = requireNovel(novelId);
        StringBuilder builder = new StringBuilder(64 * 1024);

        if (chapterId != null) {
            NovelChapter chapter = chapterMapper.selectById(chapterId);
            if (chapter == null || !novelId.equals(chapter.getNovelId())) {
                throw new BusinessException(ResultCode.NOT_FOUND, "章节不存在");
            }
            builder.append(novel.getTitle()).append(' ').append(chapter.getTitle()).append("\r\n\r\n");
            builder.append(nullToEmpty(chapter.getContent()));
            return new DownloadedTxt(trimName(novel.getTitle() + "-" + chapter.getTitle()) + ".txt",
                    builder.toString().getBytes(StandardCharsets.UTF_8));
        }

        builder.append("书名：").append(novel.getTitle()).append("\r\n");
        if (novel.getAuthor() != null && !novel.getAuthor().isBlank()) {
            builder.append("作者：").append(novel.getAuthor()).append("\r\n");
        }
        if (novel.getSourceUrl() != null && !novel.getSourceUrl().isBlank()) {
            builder.append("来源：").append(novel.getSourceUrl()).append("\r\n");
        }
        if (novel.getIntro() != null && !novel.getIntro().isBlank()) {
            builder.append("简介：").append(novel.getIntro()).append("\r\n");
        }
        builder.append("\r\n========================================\r\n\r\n");

        List<NovelChapter> chapters = chapterMapper.selectList(new LambdaQueryWrapper<NovelChapter>()
                .eq(NovelChapter::getNovelId, novelId)
                .orderByAsc(NovelChapter::getChapterIndex));
        for (NovelChapter chapter : chapters) {
            builder.append(chapter.getTitle()).append("\r\n\r\n")
                    .append(nullToEmpty(chapter.getContent()))
                    .append("\r\n\r\n");
        }
        if (chapters.isEmpty()) {
            builder.append("（暂无章节内容）\r\n");
        }
        return new DownloadedTxt(trimName(novel.getTitle()) + ".txt",
                builder.toString().getBytes(StandardCharsets.UTF_8));
    }

    private Novel requireNovel(Long id) {
        Novel novel = novelMapper.selectById(id);
        if (novel == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "小说不存在或已删除");
        }
        return novel;
    }

    private NovelSummaryVO toSummary(Novel novel) {
        NovelSummaryVO vo = new NovelSummaryVO();
        vo.setId(novel.getId());
        vo.setTitle(novel.getTitle());
        vo.setAuthor(novel.getAuthor());
        vo.setIntro(novel.getIntro());
        vo.setChapterCount(novel.getChapterCount());
        vo.setWordCount(novel.getWordCount());
        vo.setSourceUrl(novel.getSourceUrl());
        vo.setCreateTime(novel.getCreateTime());
        vo.setUpdateTime(novel.getUpdateTime());
        return vo;
    }

    private ChapterMetaVO toMeta(NovelChapter chapter) {
        ChapterMetaVO vo = new ChapterMetaVO();
        vo.setId(chapter.getId());
        vo.setChapterIndex(chapter.getChapterIndex());
        vo.setTitle(chapter.getTitle());
        vo.setWordCount(chapter.getWordCount());
        return vo;
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private String trimName(String name) {
        String cleaned = name == null ? "novel" : name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        return cleaned.isEmpty() ? "novel" : cleaned;
    }

    public record DownloadedTxt(String filename, byte[] content) {
    }
}
