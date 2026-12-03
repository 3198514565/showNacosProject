package com.shownacos.novel.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.config.NovelCrawlProperties;
import com.shownacos.novel.dto.ImportRequest;
import com.shownacos.novel.entity.Novel;
import com.shownacos.novel.entity.NovelChapter;
import com.shownacos.novel.mapper.NovelChapterMapper;
import com.shownacos.novel.mapper.NovelMapper;
import com.shownacos.novel.vo.ImportTaskVO;
import com.shownacos.novel.vo.NovelSummaryVO;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 异步导入：先解析目录并落库小说元数据，再按并发度抓取章节正文，
 * 前端通过任务 ID 轮询进度。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NovelImportService {

    private static final String RUNNING = "RUNNING";
    private static final String SUCCESS = "SUCCESS";
    private static final String FAILED = "FAILED";
    private static final long TASK_KEEP_MILLIS = TimeUnit.HOURS.toMillis(2);
    /** TXT 章节标题：第 1 章 / 第十二回 / 第三卷 之类 */
    private static final Pattern TXT_CHAPTER = Pattern.compile(
            "^[ \\t]*(第\\s*[0-9零〇一二三四五六七八九十百千两]+\\s*[章回节節卷集][^\\n]{0,40})[ \\t]*$",
            Pattern.MULTILINE);
    /** 章节标题里不应出现的句读符号，用来排除「第二章内容，情节继续」这类正文行 */
    private static final Pattern NOT_HEADING = Pattern.compile("[。！？，；：]");
    private static final int MAX_UPLOAD_CHAPTERS = 5000;

    private final NovelCrawlerService crawlerService;
    private final NovelMapper novelMapper;
    private final NovelChapterMapper chapterMapper;
    private final NovelCrawlProperties properties;

    private final ExecutorService taskExecutor = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "novel-import-task");
        thread.setDaemon(true);
        return thread;
    });

    private final Map<String, ImportTask> tasks = new ConcurrentHashMap<>();

    public ImportTaskVO start(ImportRequest request) {
        cleanupExpiredTasks();
        ImportTask task = new ImportTask(UUID.randomUUID().toString().replace("-", ""));
        tasks.put(task.getTaskId(), task);
        taskExecutor.submit(() -> doImport(task, request));
        return toVO(task);
    }

    public ImportTaskVO getTask(String taskId) {
        ImportTask task = tasks.get(taskId);
        if (task == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "导入任务不存在或已过期，请重新导入");
        }
        return toVO(task);
    }

    private void doImport(ImportTask task, ImportRequest request) {
        try {
            NovelCrawlerService.ParsedToc toc = crawlerService.parseToc(request.getUrl(), request.getTocSelector());
            String title = request.getTitle() != null && !request.getTitle().isBlank()
                    ? request.getTitle().trim()
                    : toc.getTitle();
            if (title == null || title.isBlank()) {
                title = "未命名小说";
            }
            task.setTitle(title);

            List<NovelCrawlerService.ChapterLink> chapters = new ArrayList<>(toc.getChapters());
            int limit = resolveLimit(request.getMaxChapters());
            if (chapters.size() > limit) {
                chapters = new ArrayList<>(chapters.subList(0, limit));
                task.messageHint = "目录共 " + toc.getChapters().size() + " 章，本次按上限导入前 " + limit + " 章";
            }
            if (chapters.isEmpty()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "未解析到任何章节");
            }
            task.setTotal(chapters.size());

            Novel novel = saveNovel(title, toc, request);
            task.setNovelId(novel.getId());

            fetchChapters(task, novel, chapters, request.getContentSelector());

            int success = task.getSuccess().get();
            novel.setChapterCount(success);
            novel.setWordCount((int) chapterMapper.sumWordCount(novel.getId()));
            novel.setStatus(success > 0 ? 0 : 2);
            novelMapper.updateById(novel);

            if (success == 0) {
                task.fail("所有章节抓取失败，请检查正文选择器或目标站点是否限制访问");
            } else {
                task.setStatus(SUCCESS);
                String summary = "导入完成：成功 " + success + " 章";
                if (task.getFailed().get() > 0) {
                    summary += "，失败 " + task.getFailed().get() + " 章";
                }
                if (task.messageHint != null) {
                    summary += "（" + task.messageHint + "）";
                }
                task.setMessage(summary);
            }
        } catch (BusinessException e) {
            log.warn("小说导入失败: {}", e.getMessage());
            task.fail(e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            task.fail("导入任务已中断");
        } catch (Exception e) {
            log.error("小说导入异常", e);
            task.fail("导入失败：" + e.getMessage());
        }
    }

    private Novel saveNovel(String title, NovelCrawlerService.ParsedToc toc, ImportRequest request) {
        Novel existing = novelMapper.selectOne(new LambdaQueryWrapper<Novel>()
                .eq(Novel::getSourceUrl, toc.getSourceUrl())
                .last("LIMIT 1"));
        if (existing != null) {
            chapterMapper.delete(new LambdaQueryWrapper<NovelChapter>()
                    .eq(NovelChapter::getNovelId, existing.getId()));
            existing.setTitle(title);
            existing.setAuthor(toc.getAuthor());
            existing.setIntro(toc.getIntro());
            existing.setStatus(1);
            existing.setChapterCount(0);
            existing.setWordCount(0);
            novelMapper.updateById(existing);
            return existing;
        }
        Novel novel = new Novel();
        novel.setTitle(title);
        novel.setAuthor(toc.getAuthor());
        novel.setIntro(toc.getIntro());
        novel.setSourceUrl(toc.getSourceUrl());
        novel.setChapterCount(0);
        novel.setWordCount(0);
        novel.setStatus(1);
        novelMapper.insert(novel);
        return novel;
    }

    /**
     * 导入本地 TXT：按「第 N 章」等标题自动分章，重复上传同名文件时覆盖旧内容。
     */
    public NovelSummaryVO importTxt(String filename, byte[] bytes) {
        String text = decodeText(bytes);
        if (text == null || text.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "文件内容为空，无法导入");
        }
        String title = titleFromFilename(filename);
        List<ChapterDraft> drafts = splitChapters(text);
        if (drafts.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "没有识别到可用正文");
        }
        String sourceUrl = "upload://" + title;
        Novel novel = novelMapper.selectOne(new LambdaQueryWrapper<Novel>()
                .eq(Novel::getSourceUrl, sourceUrl)
                .last("LIMIT 1"));
        if (novel == null) {
            novel = new Novel();
            novel.setTitle(title);
            novel.setAuthor("");
            novel.setIntro("");
            novel.setSourceUrl(sourceUrl);
            novel.setStatus(1);
            novel.setChapterCount(0);
            novel.setWordCount(0);
            novelMapper.insert(novel);
        } else {
            chapterMapper.delete(new LambdaQueryWrapper<NovelChapter>()
                    .eq(NovelChapter::getNovelId, novel.getId()));
        }
        int totalWords = 0;
        for (int i = 0; i < drafts.size(); i++) {
            ChapterDraft draft = drafts.get(i);
            NovelChapter chapter = new NovelChapter();
            chapter.setNovelId(novel.getId());
            chapter.setChapterIndex(i + 1);
            chapter.setTitle(draft.title());
            chapter.setContent(draft.content());
            chapter.setWordCount(draft.wordCount());
            chapter.setSourceUrl(sourceUrl);
            chapterMapper.insert(chapter);
            totalWords += draft.wordCount();
        }
        novel.setChapterCount(drafts.size());
        novel.setWordCount(totalWords);
        novelMapper.updateById(novel);
        log.info("TXT 导入完成：{}，章节={}，字数={}", title, drafts.size(), totalWords);

        NovelSummaryVO vo = new NovelSummaryVO();
        vo.setId(novel.getId());
        vo.setTitle(novel.getTitle());
        vo.setAuthor(novel.getAuthor());
        vo.setIntro(novel.getIntro());
        vo.setChapterCount(drafts.size());
        vo.setWordCount(totalWords);
        vo.setSourceUrl(sourceUrl);
        return vo;
    }

    /** 按章节标题切分正文，没有标题时整体作为一章 */
    private List<ChapterDraft> splitChapters(String text) {
        // 统一换行符，避免 Windows TXT 的 \r\n 影响行首锚点
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        List<ChapterDraft> drafts = new ArrayList<>();
        Matcher matcher = TXT_CHAPTER.matcher(normalized);
        List<int[]> headings = new ArrayList<>();
        List<String> titles = new ArrayList<>();
        while (matcher.find() && headings.size() < MAX_UPLOAD_CHAPTERS) {
            String candidate = matcher.group(1).trim();
            if (NOT_HEADING.matcher(candidate).find()) {
                continue;
            }
            headings.add(new int[]{matcher.start(), matcher.end()});
            titles.add(candidate);
        }
        if (headings.isEmpty()) {
            drafts.add(new ChapterDraft("正文", normalized.trim()));
            return drafts;
        }
        int prefixEnd = headings.get(0)[0];
        String prefix = normalized.substring(0, prefixEnd).trim();
        if (prefix.length() > 30) {
            drafts.add(new ChapterDraft("序章", prefix));
        }
        for (int i = 0; i < headings.size(); i++) {
            int bodyStart = headings.get(i)[1];
            int bodyEnd = i + 1 < headings.size() ? headings.get(i + 1)[0] : normalized.length();
            String content = normalized.substring(bodyStart, bodyEnd).trim();
            if (!content.isEmpty()) {
                drafts.add(new ChapterDraft(titles.get(i), content));
            }
        }
        return drafts;
    }

    /** TXT 常见 UTF-8 与 GBK 两种编码，先按 UTF-8 严格解码，失败再退回 GBK */
    private String decodeText(byte[] bytes) {
        try {
            CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            String text = decoder.decode(ByteBuffer.wrap(bytes)).toString();
            return stripBom(text);
        } catch (CharacterCodingException e) {
            return stripBom(new String(bytes, Charset.forName("GBK")));
        }
    }

    private String stripBom(String text) {
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    private String titleFromFilename(String filename) {
        String name = filename == null ? "" : filename;
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        name = name.trim();
        return name.isEmpty() ? "未命名小说" : name;
    }

    private record ChapterDraft(String title, String content) {
        int wordCount() {
            return content.replaceAll("\\s", "").length();
        }
    }

    private void fetchChapters(ImportTask task, Novel novel,
                               List<NovelCrawlerService.ChapterLink> chapters,
                               String contentSelector) throws InterruptedException {
        int concurrency = Math.max(1, properties.getConcurrency());
        ExecutorService pool = Executors.newFixedThreadPool(concurrency, runnable -> {
            Thread thread = new Thread(runnable, "novel-chapter-fetch");
            thread.setDaemon(true);
            return thread;
        });
        List<Future<?>> futures = new ArrayList<>(chapters.size());
        try {
            for (int i = 0; i < chapters.size(); i++) {
                final int index = i + 1;
                final NovelCrawlerService.ChapterLink link = chapters.get(i);
                futures.add(pool.submit(() -> fetchOne(task, novel, index, link, contentSelector)));
            }
            for (Future<?> future : futures) {
                try {
                    future.get();
                } catch (ExecutionException e) {
                    throw new BusinessException(ResultCode.SYSTEM_ERROR, "章节抓取线程异常：" + e.getCause());
                }
            }
        } finally {
            pool.shutdown();
        }
    }

    private void fetchOne(ImportTask task, Novel novel, int index,
                          NovelCrawlerService.ChapterLink link, String contentSelector) {
        try {
            String content = crawlerService.fetchChapterContent(link.getUrl(), contentSelector);
            if (content.isBlank() || content.replaceAll("\\s", "").length() < 20) {
                throw new BusinessException(ResultCode.REMOTE_ERROR, "正文为空或过短");
            }
            NovelChapter chapter = new NovelChapter();
            chapter.setNovelId(novel.getId());
            chapter.setChapterIndex(index);
            chapter.setTitle(link.getTitle());
            chapter.setContent(content);
            chapter.setWordCount(content.replaceAll("\\s", "").length());
            chapter.setSourceUrl(link.getUrl());
            chapterMapper.insert(chapter);
            task.getSuccess().incrementAndGet();
        } catch (Exception e) {
            task.getFailed().incrementAndGet();
            if (task.getErrors().size() < properties.getMaxErrors()) {
                task.getErrors().add("第 " + index + " 章「" + link.getTitle() + "」：" + e.getMessage());
            }
            log.warn("章节抓取失败 index={}, url={}, reason={}", index, link.getUrl(), e.getMessage());
        } finally {
            task.getFinished().incrementAndGet();
        }
    }

    private int resolveLimit(Integer requestLimit) {
        int limit = properties.getMaxChapters();
        if (requestLimit != null && requestLimit > 0) {
            limit = Math.min(limit, requestLimit);
        }
        return limit;
    }

    private void cleanupExpiredTasks() {
        long now = System.currentTimeMillis();
        tasks.entrySet().removeIf(entry -> now - entry.getValue().getCreatedAt() > TASK_KEEP_MILLIS);
    }

    private ImportTaskVO toVO(ImportTask task) {
        ImportTaskVO vo = new ImportTaskVO();
        vo.setTaskId(task.getTaskId());
        vo.setStatus(task.getStatus());
        vo.setTitle(task.getTitle());
        vo.setTotal(task.getTotal());
        vo.setFinished(task.getFinished().get());
        vo.setSuccess(task.getSuccess().get());
        vo.setFailed(task.getFailed().get());
        vo.setNovelId(task.getNovelId());
        vo.setMessage(task.getMessage());
        synchronized (task.getErrors()) {
            vo.setErrors(new ArrayList<>(task.getErrors()));
        }
        return vo;
    }

    /**
     * 内存中的任务状态，进程重启后丢失（可通过重新导入恢复）。
     */
    @Data
    private static class ImportTask {

        private final String taskId;

        private final long createdAt = System.currentTimeMillis();

        private volatile String status = RUNNING;

        private volatile String title;

        private volatile int total;

        private volatile Long novelId;

        private volatile String message;

        private String messageHint;

        private final AtomicInteger finished = new AtomicInteger();

        private final AtomicInteger success = new AtomicInteger();

        private final AtomicInteger failed = new AtomicInteger();

        private final List<String> errors = Collections.synchronizedList(new ArrayList<>());

        void fail(String reason) {
            this.status = FAILED;
            this.message = reason == null || reason.isBlank() ? "导入失败" : reason;
        }
    }
}
