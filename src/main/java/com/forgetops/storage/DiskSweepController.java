package com.forgetops.storage;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Day 23: is what was erased gone from the files of Postgres too? And: sweep now (admin). */
@RestController
@RequestMapping("/api/v1/storage/sweep")
public class DiskSweepController {

    private final DiskSweep sweep;

    public DiskSweepController(DiskSweep sweep) {
        this.sweep = sweep;
    }

    @GetMapping
    public DiskSweep.View view() {
        return sweep.view();
    }

    @PostMapping
    public DiskSweep.Result run() {
        return sweep.run();
    }
}
