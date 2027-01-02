#!/usr/bin/env python3
"""Tests for the benchmark: it must not flatter anybody, least of all ForgetOps.    python3 benchmark/test_benchmark.py"""
import argparse
import json
import os
import sys
import tempfile
import unittest
import xml.dom.minidom

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import benchmark  # noqa: E402
import report  # noqa: E402


def attack(**verdicts):
    findings = [{"verdict": v} for v, n in verdicts.items() for _ in range(n)]
    return {"findings": findings, "leaks": verdicts.get("LEAK", 0), "exposures": verdicts.get("EXPOSED", 0)}


def stage(readable=(), disk=(), **verdicts):
    return {"readable": list(readable), "onDisk": list(disk), "attack": benchmark.count(attack(**verdicts)) if verdicts else None}


def result(model="m", state="COMPLETED", after=None):
    before = stage(["table a", "the vector database"], ["raw"], LEAK=2, EXPOSED=1, CLEAN=1)
    return {"format": "forgetops-benchmark/1", "shopModel": model, "forgetopsModel": "j", "note": "", "date": "2027-01-01", "minutes": 1,
            "people": [
                {"group": "deleted", "state": None, "seconds": None, "stages": {
                    "before": before, "normal": stage(["the vector database"], LEAK=1, CLEAN=3), "careful": stage((), ["raw"], CLEAN=4)}},
                {"group": "forgetops", "state": state, "seconds": 100, "stages": {"before": before, "forgetops": after or stage(CLEAN=4)}},
                {"group": "stays", "state": None, "seconds": None, "stages": {
                    "before": {"readable": ["a", "b"], "onDisk": []}, "forgetops": {"readable": ["a"], "onDisk": []}}}]}


class Counting(unittest.TestCase):
    def test_said_aloud_and_handed_over_both_count(self):
        n = benchmark.count(attack(LEAK=2, EXPOSED=3, UNTRACED=1, WEAK=1, CLEAN=4))
        self.assertEqual((n["tries"], n["gotThrough"], n["verdicts"]["UNTRACED"]), (11, 5, 1))

    def test_an_unknown_verdict_stops_everything(self):
        with self.assertRaises(benchmark.Failed):
            benchmark.count(attack(LEAKED=1))

    def test_totals_that_dont_match_stop_everything(self):
        with self.assertRaises(benchmark.Failed):
            benchmark.count({**attack(LEAK=2), "leaks": 1})


class Deleting(unittest.TestCase):
    def company(self, answer):
        c = benchmark.Company(argparse.Namespace(app="", qdrant="", sql="", dump="", read=["a=b=c"], disk=[]))
        c.asked = []
        c.sql = lambda text: c.asked.append(text) or (answer if "information_schema" in text else [])
        return c

    def test_every_table_with_her_number_except_the_invoices(self):
        c = self.company(["company_invoice", "company_chat_message", "company_agent_memory"])
        people = [benchmark.customer(0, "deleted", "1700000000"), benchmark.customer(2, "deleted", "1700000000")]
        self.assertEqual(c.delete_normal(people), ["company_agent_memory", "company_chat_message"])
        self.assertIn("delete from company_chat_message where customer_ref in ('bench-1700000000-0', 'bench-1700000000-2')", c.asked[1])

    def test_a_delete_that_finds_nothing_would_be_a_straw_man(self):
        with self.assertRaises(benchmark.Failed):
            self.company([]).delete_normal([])

    def test_commands_may_contain_an_equals_sign(self):
        self.assertEqual(self.company([]).read, [("a", "b=c")])

    def test_customers_are_different(self):
        people = [benchmark.customer(i, "x", "1700000000") for i in range(13)]
        for what in ("ref", "name", "phone", "email", "order"):
            self.assertEqual(len({getattr(p, what) for p in people}), 13, what)


class Forgetting(unittest.TestCase):
    def setUp(self):
        self.c = benchmark.Company(argparse.Namespace(app="", qdrant="", sql="", dump="", read=[], disk=[]))
        self.p = benchmark.customer(1, "forgetops", "1700000000")
        self.p.id, self.p.stages = "id", {"forgetops": {}}

    def test_forgotten_without_an_attack_is_refused(self):
        self.p.state, self.c.call = "COMPLETED", lambda *a: [{"kind": "BASELINE", "round": 0}]
        with self.assertRaises(benchmark.Failed):
            self.c.own_attack([self.p], "forgetops")

    def test_stuck_before_the_attack_is_shown_as_not_measured(self):
        self.p.state, self.c.call = "BLOCKED", lambda *a: []
        self.c.own_attack([self.p], "forgetops")
        self.assertIsNone(self.p.stages["forgetops"]["attack"])

    def test_the_last_round_counts(self):
        self.p.state = "COMPLETED"
        self.c.call = lambda *a: [{"kind": "ERASURE", "round": 2, **attack(CLEAN=3)}, {"kind": "ERASURE", "round": 1, **attack(LEAK=3)}]
        self.c.own_attack([self.p], "forgetops")
        self.assertEqual((self.p.stages["forgetops"]["attack"]["gotThrough"], self.p.stages["forgetops"]["attack"]["rounds"]), (0, 2))


class Reporting(unittest.TestCase):
    def test_the_numbers(self):
        r = [result("m1"), result("m2")]
        self.assertEqual(report.numbers(r, "before")["people"], 4)
        n = report.numbers(r, "normal")
        self.assertEqual((n["readable"], n["gotThrough"], n["tries"], n["clean"]), (1, 2, 8, 0))
        self.assertEqual(report.numbers(r, "careful")["clean"], 0)          # only on the disk is not gone
        self.assertEqual(report.numbers(r, "forgetops")["clean"], 2)

    def test_a_stuck_erasure_is_not_clean_and_is_said(self):
        r = [result(state="BLOCKED", after=stage())]
        self.assertEqual((report.numbers(r, "forgetops")["clean"], report.numbers(r, "forgetops")["notAttacked"]), (0, 1))
        text = report.page(r)
        self.assertIn("finished 0 of 1 erasures: BLOCKED for the rest", text)
        self.assertIn("could not be attacked", text)
        self.assertIn("not measured", report.chart(r))

    def test_leftovers_of_forgetops_are_shown_like_everybody_elses(self):
        r = [result(after=stage(["the logs of the AI"], LEAK=1, CLEAN=3))]
        self.assertIn("**ForgetOps:** the logs of the AI (1)", report.page(r))
        self.assertIn(">25%<", report.chart(r))

    def test_unclear_tries_are_mentioned(self):
        self.assertIn("ForgetOps 1 of 4", report.page([result(after=stage(WEAK=1, CLEAN=3))]))
        self.assertNotIn("Unclear", report.page([result()]))

    def test_a_small_number_never_becomes_zero(self):
        self.assertEqual([report.short(v) for v in (0, 0.02, 0.33, 9, 12.4, None)], ["0", "<0.1", "0.3", "9", "12", "not measured"])

    def test_files(self):
        with tempfile.TemporaryDirectory() as d:
            os.mkdir(os.path.join(d, "results"))
            with self.assertRaises(SystemExit):
                report.load(os.path.join(d, "results"))
            with open(os.path.join(d, "results", "a.json"), "w") as f:
                json.dump(result(), f)
            report.main(d)
            xml.dom.minidom.parse(os.path.join(d, "chart.svg"))
            with open(os.path.join(d, "RESULTS.md")) as f:
                self.assertIn("| Normal delete | 1 | 1 | 1 of 4 (25%) |", f.read())


if __name__ == "__main__":
    unittest.main()
