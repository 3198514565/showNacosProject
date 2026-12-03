package com.shownacos.novel.generate.controller;

import com.shownacos.common.result.Result;
import com.shownacos.novel.generate.dto.GenerateRequest;
import com.shownacos.novel.generate.dto.ReplayRequest;
import com.shownacos.novel.generate.dto.RetryRequest;
import com.shownacos.novel.generate.dto.SplitRequest;
import com.shownacos.novel.generate.dto.WorkflowImportRequest;
import com.shownacos.novel.generate.service.ComfyWorkflowService;
import com.shownacos.novel.generate.service.GenerationService;
import com.shownacos.novel.generate.vo.GenerateStatusVO;
import com.shownacos.novel.generate.vo.GenerationJobVO;
import com.shownacos.novel.generate.vo.SplitResultVO;
import com.shownacos.novel.generate.vo.WorkflowOptionVO;
import com.shownacos.novel.generate.vo.WorkflowRequirementVO;
import com.shownacos.novel.media.dto.CharacterSaveRequest;
import com.shownacos.novel.media.service.CharacterLibraryService;
import com.shownacos.novel.media.vo.CharacterVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 内容生成：调用本机 ComfyUI，把文字生成图片 / 视频。
 */
@Tag(name = "内容生成")
@RestController
@RequestMapping("/api/generate")
@RequiredArgsConstructor
public class GenerateController {

    private final GenerationService generationService;

    private final CharacterLibraryService characterLibraryService;

    private final ComfyWorkflowService comfyWorkflowService;

    @Operation(summary = "ComfyUI 状态", description = "本机 ComfyUI 是否可用，以及可用的图片 / 视频模型")
    @GetMapping("/status")
    public Result<GenerateStatusVO> status() {
        return Result.success(generationService.status());
    }

    @Operation(summary = "预览自动分段", description = "把一次粘贴的长文本按空行 / 序号 / 句末标点切分，返回预计生成的数量")
    @PostMapping("/split")
    public Result<SplitResultVO> split(@Valid @RequestBody SplitRequest request) {
        List<String> segments = generationService.split(request.getText(), request.getSegments());
        return Result.success(new SplitResultVO(segments.size(), segments));
    }

    @Operation(summary = "提交生成任务", description = "按段落逐段调用 ComfyUI 生成图片或视频，产物写入媒体库")
    @PostMapping("/submit")
    public Result<GenerationJobVO> submit(@Valid @RequestBody GenerateRequest request) {
        return Result.success(generationService.submit(request));
    }

    @Operation(summary = "查询生成进度", description = "轮询任务状态与每段的结果文件")
    @GetMapping("/job/{id}")
    public Result<GenerationJobVO> job(@PathVariable String id) {
        return Result.success(generationService.job(id));
    }

    @Operation(summary = "最近任务列表", description = "刷新页面后据此恢复任务面板：排队中 / 运行中 / 已结束都在")
    @GetMapping("/jobs")
    public Result<List<GenerationJobVO>> jobs() {
        return Result.success(generationService.jobs());
    }

    @Operation(summary = "取消任务", description = "排队中的直接取消；正在跑的会中断 ComfyUI 当前执行")
    @PostMapping("/job/{id}/cancel")
    public Result<GenerationJobVO> cancel(@PathVariable String id) {
        return Result.success(generationService.cancel(id));
    }

    @Operation(summary = "重试失败段", description = "只重跑失败 / 指定的段，已成功的图保留；默认换种子")
    @PostMapping("/job/{id}/retry")
    public Result<GenerationJobVO> retry(@PathVariable String id,
                                         @RequestBody(required = false) RetryRequest request) {
        RetryRequest body = request == null ? new RetryRequest() : request;
        return Result.success(generationService.retry(id, body.getIndexes(), body.getNewSeed()));
    }

    @Operation(summary = "找回丢失的图", description = "对失败段查询 ComfyUI 历史记录，把已产出但没下载成功的文件补回媒体库")
    @PostMapping("/job/{id}/reconcile")
    public Result<GenerationJobVO> reconcile(@PathVariable String id) {
        return Result.success(generationService.reconcile(id));
    }

    @Operation(summary = "清理已结束任务", description = "删除完成 / 失败 / 取消的任务记录，排队与运行中的保留")
    @PostMapping("/jobs/clear")
    public Result<Void> clearJobs() {
        generationService.clearFinished();
        return Result.success(null);
    }

    @Operation(summary = "再来一张", description = "按媒体库里保存的生成参数重新提交，默认换随机种子")
    @PostMapping("/replay")
    public Result<GenerationJobVO> replay(@RequestBody ReplayRequest request) {
        return Result.success(generationService.replay(request));
    }

    @Operation(summary = "工作流列表", description = "页面导入到服务端的工作流 + ComfyUI 里保存的工作流")
    @GetMapping("/workflows")
    public Result<List<WorkflowOptionVO>> workflows() {
        return Result.success(comfyWorkflowService.list());
    }

    @Operation(summary = "导入工作流", description = "把 ComfyUI 导出的工作流 JSON 保存到服务端，生成时可选")
    @PostMapping("/workflows")
    public Result<WorkflowOptionVO> importWorkflow(@RequestBody WorkflowImportRequest request) {
        return Result.success(comfyWorkflowService.importWorkflow(request.getName(), request.getWorkflow()));
    }

    @Operation(summary = "删除导入的工作流", description = "只删页面导入的，不动 ComfyUI 自己的文件")
    @DeleteMapping("/workflows/{id}")
    public Result<Void> deleteWorkflow(@PathVariable String id) {
        comfyWorkflowService.delete(id);
        return Result.success(null);
    }

    @Operation(summary = "工作流输入需求", description = "选中工作流后前端据此渲染必填项，并提示缺失的模型")
    @GetMapping("/workflows/requirements")
    public Result<WorkflowRequirementVO> workflowRequirements(@RequestParam String id) {
        return Result.success(comfyWorkflowService.requirements(id));
    }

    @Operation(summary = "获取角色列表", description = "内置预设角色 + 服务端已保存的自定义角色，刷新 / 换浏览器都能拿到")
    @GetMapping("/characters")
    public Result<List<CharacterVO>> getCharacters() {
        return Result.success(characterLibraryService.list());
    }

    @Operation(summary = "保存自定义角色", description = "新增或修改，服务端落盘，返回保存后的完整角色")
    @PostMapping("/characters")
    public Result<CharacterVO> saveCharacter(@Valid @RequestBody CharacterSaveRequest request) {
        return Result.success(characterLibraryService.save(request));
    }

    @Operation(summary = "删除自定义角色")
    @DeleteMapping("/characters/{id}")
    public Result<Void> deleteCharacter(@PathVariable String id) {
        characterLibraryService.delete(id);
        return Result.success(null);
    }
}
