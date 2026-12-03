package com.shownacos.novel.controller;

import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.Result;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.dto.CategoryBooksRequest;
import com.shownacos.novel.dto.ImportRequest;
import com.shownacos.novel.dto.NovelSearchRequest;
import com.shownacos.novel.dto.OnlineChapterRequest;
import com.shownacos.novel.dto.SiteCategoryRequest;
import com.shownacos.novel.service.NovelCrawlerService;
import com.shownacos.novel.service.NovelImportService;
import com.shownacos.novel.service.NovelService;
import com.shownacos.novel.vo.CategoryBooksVO;
import com.shownacos.novel.vo.ChapterContentVO;
import com.shownacos.novel.vo.ImportTaskVO;
import com.shownacos.novel.vo.NovelDetailVO;
import com.shownacos.novel.vo.NovelSearchItemVO;
import com.shownacos.novel.vo.NovelSearchResultVO;
import com.shownacos.novel.vo.NovelSummaryVO;
import com.shownacos.novel.vo.OnlineChapterVO;
import com.shownacos.novel.vo.OnlineTocVO;
import com.shownacos.novel.vo.SiteCategoryVO;
import com.shownacos.novel.vo.TocPreviewVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

@Tag(name = "小说阅读")
@RestController
@RequestMapping("/api/novels")
@RequiredArgsConstructor
public class NovelController {

    private final NovelService novelService;
    private final NovelImportService novelImportService;
    private final NovelCrawlerService novelCrawlerService;

    @Operation(summary = "书架列表", description = "支持按书名或作者关键词过滤")
    @GetMapping
    public Result<List<NovelSummaryVO>> list(@RequestParam(required = false) String keyword) {
        return Result.success(novelService.list(keyword));
    }

    @Operation(summary = "小说详情与完整目录")
    @GetMapping("/{id}")
    public Result<NovelDetailVO> detail(@PathVariable Long id) {
        return Result.success(novelService.detail(id));
    }

    @Operation(summary = "章节正文")
    @GetMapping("/{id}/chapters/{chapterId}")
    public Result<ChapterContentVO> chapter(@PathVariable Long id, @PathVariable Long chapterId) {
        return Result.success(novelService.chapter(id, chapterId));
    }

    @Operation(summary = "站内搜索小说", description = "自动识别站点搜索框或使用搜索地址模板，返回可导入的书籍列表")
    @PostMapping("/search")
    public Result<NovelSearchResultVO> search(@Valid @RequestBody NovelSearchRequest request) {
        NovelCrawlerService.SearchResult result = novelCrawlerService.search(
                request.getKeyword(), request.getSiteUrl(), request.getSearchUrlTemplate(), request.getLimit());
        NovelSearchResultVO vo = new NovelSearchResultVO();
        vo.setKeyword(result.getKeyword());
        vo.setSearchUrl(result.getSearchUrl());
        vo.setSiteName(result.getSiteName());
        vo.setTotal(result.getItems().size());
        for (NovelCrawlerService.SearchItem item : result.getItems()) {
            vo.getItems().add(toItemVO(item));
        }
        return Result.success(vo);
    }

    private NovelSearchItemVO toItemVO(NovelCrawlerService.SearchItem item) {
        NovelSearchItemVO itemVO = new NovelSearchItemVO();
        itemVO.setTitle(item.getTitle());
        itemVO.setAuthor(item.getAuthor());
        itemVO.setCoverUrl(item.getCoverUrl());
        itemVO.setIntro(item.getIntro());
        itemVO.setSourceUrl(item.getSourceUrl());
        return itemVO;
    }

    @Operation(summary = "站点分类列表", description = "识别目标站点导航里的分类，供按分类浏览")
    @PostMapping("/categories")
    public Result<List<SiteCategoryVO>> categories(@Valid @RequestBody SiteCategoryRequest request) {
        return Result.success(novelCrawlerService.listCategories(request.getSiteUrl()).stream()
                .map(link -> new SiteCategoryVO(link.getName(), link.getUrl()))
                .toList());
    }

    @Operation(summary = "按分类浏览书籍", description = "抓取分类页的书籍列表，并返回下一页地址")
    @PostMapping("/category-books")
    public Result<CategoryBooksVO> categoryBooks(@Valid @RequestBody CategoryBooksRequest request) {
        NovelCrawlerService.CategoryBooks books =
                novelCrawlerService.listCategoryBooks(request.getUrl(), request.getLimit());
        CategoryBooksVO vo = new CategoryBooksVO();
        vo.setCategoryUrl(books.getCategoryUrl());
        vo.setNextPageUrl(books.getNextPageUrl());
        vo.setTotal(books.getItems().size());
        for (NovelCrawlerService.SearchItem item : books.getItems()) {
            vo.getItems().add(toItemVO(item));
        }
        return Result.success(vo);
    }

    @Operation(summary = "解析目录预览", description = "导入前确认书名、作者与章节识别结果")
    @PostMapping("/preview")
    public Result<TocPreviewVO> preview(@Valid @RequestBody ImportRequest request) {
        NovelCrawlerService.ParsedToc toc = novelCrawlerService.parseToc(request.getUrl(), request.getTocSelector());
        return Result.success(novelCrawlerService.toPreview(toc));
    }

    @Operation(summary = "在线阅读目录", description = "不落库，直接解析目录页返回章节链接，供站内搜索结果直接阅读")
    @PostMapping("/online/toc")
    public Result<OnlineTocVO> onlineToc(@Valid @RequestBody ImportRequest request) {
        NovelCrawlerService.ParsedToc toc = novelCrawlerService.parseToc(request.getUrl(), request.getTocSelector());
        OnlineTocVO vo = new OnlineTocVO();
        vo.setTitle(toc.getTitle());
        vo.setAuthor(toc.getAuthor());
        vo.setIntro(toc.getIntro());
        vo.setSourceUrl(toc.getSourceUrl());
        vo.setSinglePage(toc.isSinglePage());
        vo.setChapterCount(toc.getChapters().size());
        vo.setWarnings(toc.getWarnings());
        List<NovelCrawlerService.ChapterLink> links = toc.getChapters();
        for (int i = 0; i < links.size(); i++) {
            NovelCrawlerService.ChapterLink link = links.get(i);
            OnlineTocVO.ChapterItemVO item = new OnlineTocVO.ChapterItemVO();
            item.setIndex(i + 1);
            item.setTitle(link.getTitle());
            item.setUrl(link.getUrl());
            vo.getChapters().add(item);
        }
        return Result.success(vo);
    }

    @Operation(summary = "在线阅读章节正文", description = "不落库，直接抓取并清洗章节正文")
    @PostMapping("/online/chapter")
    public Result<OnlineChapterVO> onlineChapter(@Valid @RequestBody OnlineChapterRequest request) {
        String content = novelCrawlerService.fetchChapterContent(request.getUrl(), request.getContentSelector());
        OnlineChapterVO vo = new OnlineChapterVO();
        vo.setUrl(request.getUrl());
        vo.setContent(content);
        return Result.success(vo);
    }

    @Operation(summary = "从网页导入小说", description = "异步抓取章节，返回任务 ID 供轮询进度")
    @PostMapping("/import")
    public Result<ImportTaskVO> importNovel(@Valid @RequestBody ImportRequest request) {
        return Result.success(novelImportService.start(request));
    }

    @Operation(summary = "查询导入进度")
    @GetMapping("/import/{taskId}")
    public Result<ImportTaskVO> importTask(@PathVariable String taskId) {
        return Result.success(novelImportService.getTask(taskId));
    }

    @Operation(summary = "上传 TXT 导入小说", description = "按章节标题自动分章并加入书架，同名文件重复上传会覆盖")
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<NovelSummaryVO> uploadTxt(@RequestParam("file") MultipartFile file) throws IOException {
        if (file.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "请选择要导入的 TXT 文件");
        }
        return Result.success(novelImportService.importTxt(file.getOriginalFilename(), file.getBytes()));
    }

    @Operation(summary = "下载整本 TXT")
    @GetMapping("/{id}/download")
    public ResponseEntity<byte[]> download(@PathVariable Long id) {
        NovelService.DownloadedTxt txt = novelService.buildTxt(id, null);
        return txtResponse(txt);
    }

    @Operation(summary = "下载单章 TXT")
    @GetMapping("/{id}/chapters/{chapterId}/download")
    public ResponseEntity<byte[]> downloadChapter(@PathVariable Long id, @PathVariable Long chapterId) {
        NovelService.DownloadedTxt txt = novelService.buildTxt(id, chapterId);
        return txtResponse(txt);
    }

    @Operation(summary = "删除小说")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        novelService.delete(id);
        return Result.success();
    }

    private ResponseEntity<byte[]> txtResponse(NovelService.DownloadedTxt txt) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "plain", StandardCharsets.UTF_8));
        String encoded = URLEncoder.encode(txt.filename(), StandardCharsets.UTF_8).replace("+", "%20");
        headers.set(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"novel.txt\"; filename*=UTF-8''" + encoded);
        headers.setContentLength(txt.content().length);
        return new ResponseEntity<>(txt.content(), headers, HttpStatus.OK);
    }
}
