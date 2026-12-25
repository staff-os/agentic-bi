package io.staffos.app.web;

import io.staffos.app.intelligence.AnalysisRatings;
import io.staffos.app.intelligence.AnalysisRatings.AnalysisRating;
import io.staffos.app.intelligence.AnalysisRatings.RatedAnalysis;
import io.staffos.governance.security.CurrentScope;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 收件人评价自己收到的自动分析。 */
@RestController
@RequestMapping("/api/v1/monitor/analyses")
public class AnalysisRatingController {
    private final AnalysisRatings ratings;

    public AnalysisRatingController(AnalysisRatings ratings) {
        this.ratings = ratings;
    }

    @GetMapping
    public List<RatedAnalysis> myAnalyses() {
        return ratings.mine(CurrentScope.get());
    }

    @PutMapping("/{finding}/rating")
    public AnalysisRating rateAnalysis(
            @PathVariable String finding, @RequestBody AnalysisRating rating) {
        return ratings.rate(CurrentScope.get(), finding, rating);
    }
}
