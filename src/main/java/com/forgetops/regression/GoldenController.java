package com.forgetops.regression;

import com.forgetops.regression.GoldenModel.Run;
import com.forgetops.regression.GoldenModel.RunRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 *   POST /api/v1/golden/{suite}/runs   {"label":"before", "questions":[...]}                      baseline
 *   POST /api/v1/golden/{suite}/runs   {"label":"after", "compareTo":"before", "questions":[...]} compare
 * The answers come back to the operator; only their hashes are kept.
 */
@RestController
public class GoldenController {

    private final GoldenRegression regression;

    public GoldenController(GoldenRegression regression) {
        this.regression = regression;
    }

    @PostMapping("/api/v1/golden/{suite}/runs")
    public Run run(@PathVariable("suite") String suite, @Valid @RequestBody RunRequest request) {
        return regression.run(suite, request);
    }
}
