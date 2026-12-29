package io.staffos.app.web;

import io.staffos.app.store.QuestionFiles;
import io.staffos.app.store.QuestionFiles.FileInspection;
import io.staffos.app.store.QuestionFiles.QuestionFileView;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/question-files")
public class QuestionFileController {
    private final QuestionFiles files;

    public QuestionFileController(QuestionFiles files) {
        this.files = files;
    }

    /** 只检查结构，不保存文件或返回单元格值。 */
    @PostMapping(value = "/inspect", consumes = "multipart/form-data")
    public FileInspection inspectQuestionFile(
            @RequestParam MultipartFile file, @RequestParam(defaultValue = "") String sheet) {
        return files.inspect(CurrentScope.get(), file, sheet);
    }

    @PostMapping(consumes = "multipart/form-data")
    @Audited("question.file-upload")
    public QuestionFileView uploadQuestionFile(
            @RequestParam MultipartFile file,
            @RequestParam(defaultValue = "") String sheet,
            @RequestParam(defaultValue = "") String timeField,
            @RequestParam(defaultValue = "") List<String> measures) {
        return files.upload(CurrentScope.get(), file, sheet, timeField, measures);
    }

    @GetMapping
    public List<QuestionFileView> questionFiles() {
        return files.list(CurrentScope.get());
    }

    @GetMapping("/{key}")
    public QuestionFileView questionFile(@PathVariable String key) {
        return files.view(CurrentScope.get(), key);
    }

    public record QuestionFileAdjustment(
            @NotNull @Size(max = 64) String timeField,
            @NotNull @Size(max = 100) List<@NotBlank @Size(max = 80) String> measures) {}

    @PostMapping("/{key}/adjust")
    @Audited("question.file-adjust")
    public QuestionFileView adjustQuestionFile(
            @PathVariable String key, @Valid @RequestBody QuestionFileAdjustment input) {
        return files.adjust(CurrentScope.get(), key, input.timeField(), input.measures());
    }

    @DeleteMapping("/{key}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Audited("question.file-delete")
    public void deleteQuestionFile(@PathVariable String key) {
        files.delete(CurrentScope.get(), key);
    }
}
