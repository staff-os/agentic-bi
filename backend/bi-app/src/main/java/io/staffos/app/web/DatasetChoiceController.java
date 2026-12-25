package io.staffos.app.web;

import io.staffos.app.intelligence.DatasetChoiceRuntime;
import io.staffos.app.intelligence.DatasetChoiceRuntime.ChoiceChange;
import io.staffos.app.intelligence.DatasetChoiceRuntime.ChoiceView;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 没有指定数据集时是否由系统选择：所有人可以查看，只有租户管理员可以切换。 */
@RestController
@RequestMapping("/api/v1/semantic/dataset-choice")
public class DatasetChoiceController {
    private final DatasetChoiceRuntime runtime;

    public DatasetChoiceController(DatasetChoiceRuntime runtime) {
        this.runtime = runtime;
    }

    @GetMapping
    public ChoiceView datasetChoice() {
        return runtime.view(CurrentScope.get());
    }

    @Audited("dataset.choice")
    @PutMapping
    public ChoiceView changeDatasetChoice(@RequestBody ChoiceChange change) {
        return runtime.change(CurrentScope.get(), change);
    }
}
