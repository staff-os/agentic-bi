package io.staffos.app.web;

import io.staffos.app.intelligence.AnswerReuse;
import io.staffos.governance.security.CurrentScope;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ReuseController {
    private final AnswerReuse reuse;

    public ReuseController(AnswerReuse reuse) {
        this.reuse = reuse;
    }

    @PostMapping("/api/v1/reuse/preview")
    public AnswerReuse.ReuseDecision previewReuse(@RequestBody AnswerReuse.ReuseRequest request) {
        return reuse.preview(CurrentScope.get(), request);
    }
}
