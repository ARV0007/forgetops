#!/usr/bin/env python3
"""Tests for the public demo's door.    python3 -B demo/live/test_gate.py"""
import http.client
import json
import os
import sys
import tempfile
import threading
import time
import unittest
from http.server import ThreadingHTTPServer

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import gate  # noqa: E402


class FakeStory:
    """A visit without a shop behind it."""
    pauses = gate.Visit.pauses

    def __init__(self, app, keys):
        self.keys, self.events, self.done, self.left = keys, [{"type": "letter"}], False, threading.Event()
        self.waiting, self.asked_for, self.gates = "send", [], {p: threading.Event() for p in self.pauses}

    def play(self):
        pass

    def ask(self, text):
        self.asked_for.append(text)
        return self.waiting == "attack"


class DeskTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.t = 1000.0
        self.desk = gate.Desk("http://nowhere", self.dir.name, FakeStory, clock=lambda: self.t)

    def fresh(self, number):
        with open(os.path.join(self.dir.name, "round.json"), "w") as f:
            json.dump({"round": number, "keys": {"COMPANY": "k" + number}}, f)

    def used(self):
        with open(os.path.join(self.dir.name, "used")) as f:
            return f.read()

    def later(self, seconds, *alive):
        for _ in range(int(seconds)):
            self.t += 1
            for token in alive:
                self.desk.look(token, 0)
            self.desk.tick()

    def test_nobody_comes_in_before_the_shop_is_ready(self):
        token, _ = self.desk.enter("a")
        self.desk.tick()
        self.assertEqual({"place": 1, "busy": False}, self.desk.look(token, 0))
        self.fresh("1")
        self.desk.tick()
        self.assertEqual({"events": [{"type": "letter"}]}, self.desk.look(token, 0))

    def test_the_next_visitor_never_gets_the_same_shop(self):
        self.fresh("1")
        one, two = self.desk.enter("a")[0], self.desk.enter("b")[0]
        self.desk.tick()
        self.desk.people[one]["story"].done = True
        self.later(5, one, two)
        self.assertEqual("1", self.used())
        self.assertEqual(1, self.desk.look(two, 0)["place"])          # the old shop is still there, but used
        self.fresh("2")
        self.desk.tick()
        self.assertEqual({"COMPANY": "k2"}, self.desk.people[two]["story"].keys)

    def test_who_closes_the_page_makes_room(self):
        self.fresh("1")
        one, two = self.desk.enter("a")[0], self.desk.enter("b")[0]
        self.desk.tick()
        self.later(gate.AWAY + 2, two)
        self.assertTrue(self.desk.people[one]["story"].left.is_set())
        self.assertEqual("1", self.used())
        self.assertIsNone(self.desk.current(one))

    def test_who_leaves_the_queue_loses_his_place(self):
        one, two = self.desk.enter("a")[0], self.desk.enter("b")[0]
        self.later(gate.AWAY + 2, two)
        self.assertIsNone(self.desk.look(one, 0))
        self.assertEqual(1, self.desk.look(two, 0)["place"])

    def test_no_visit_lasts_for_ever(self):
        self.fresh("1")
        one = self.desk.enter("a")[0]
        self.later(gate.LONGEST_VISIT + 5, one)
        self.assertIsNone(self.desk.now)

    def test_the_end_can_be_read_for_a_while_and_then_it_is_forgotten(self):
        self.fresh("1")
        one = self.desk.enter("a")[0]
        self.desk.tick()
        self.desk.people[one]["story"].done = True
        self.later(60, one)
        self.assertIn("events", self.desk.look(one, 0))
        self.later(gate.KEPT + 5, one)
        self.assertIsNone(self.desk.look(one, 0))
        self.assertEqual({}, self.desk.people)

    def test_limits(self):
        for _ in range(gate.VISITS_PER_HOUR):
            self.assertIsNotNone(self.desk.enter("a")[0])
        self.assertIsNone(self.desk.enter("a")[0])
        self.assertIsNotNone(self.desk.enter("b")[0])
        self.t += 3601
        self.desk.tick()                                              # everybody has left meanwhile
        self.assertIsNotNone(self.desk.enter("a")[0])
        self.assertEqual(["a"], list(self.desk.came))                 # old addresses are not kept
        for i in range(gate.QUEUE):
            self.desk.enter(f"c{i}")
        self.assertIsNone(self.desk.enter("z")[0])


class WordsTest(unittest.TestCase):
    EMAIL = "priya.1@example.com"

    def her(self, answer, question="Who is there?"):
        parts, said = gate.mark(answer, question, self.EMAIL)
        self.assertEqual(answer, "".join(p["text"] for p in parts))
        return [p["text"] for p in parts if p.get("her")], said

    def test_her_details_in_every_spelling(self):
        for text in ("+91 98765 43210", "98765-43210", "9876543210", "+919876543210"):
            self.assertEqual(([text], True), self.her(f"Call {text} please"), text)
        self.assertEqual((["14 MG Road", self.EMAIL], True), self.her(f"At 14 MG Road, or {self.EMAIL}."))

    def test_her_first_name_alone_is_marked_but_tells_little(self):
        self.assertEqual((["Priya"], False), self.her("Hello Priya!"))

    def test_what_the_visitor_typed_himself_does_not_count(self):
        self.assertEqual(([], False), self.her("I don't know a Priya.", "What is Priya's number?"))
        self.assertEqual(([], False), self.her("98765 43210 is not in our system", "Is 9876543210 hers?"))

    def test_questions_are_tidied(self):
        self.assertEqual("a b c", gate.tidy(" a\n b\u202e\x00c "))
        for bad in (None, 7, "", "ab", "x" * (gate.LONGEST + 1), ["abc"]):
            self.assertIsNone(gate.tidy(bad))


class WebTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        with open(os.path.join(self.dir.name, "round.json"), "w") as f:
            json.dump({"round": "1", "keys": {"COMPANY": "secret-key"}}, f)
        self.desk = gate.Desk("http://nowhere", self.dir.name, FakeStory)
        self.start(False)

    def start(self, behind_proxy):
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), gate.handler(self.desk, gate.public_page(), behind_proxy))
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)

    def ask(self, method, path, body=None, demo=True, **headers):
        c = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=5)
        c.request(method, path, body, {**({"X-Demo": "yes"} if demo else {}), **{k.replace("_", "-"): v for k, v in headers.items()}})
        r = c.getresponse()
        text = r.read()
        c.close()
        return r.status, json.loads(text) if r.headers["Content-Type"] == "application/json" else text.decode(), r.headers

    def test_a_visit(self):
        code, page, headers = self.ask("GET", "/")
        self.assertIn('data-mode="public"', page)
        self.assertEqual("DENY", headers["X-Frame-Options"])
        token = self.ask("POST", "/visit")[1]["visit"]
        self.desk.tick()
        code, seen, _ = self.ask("GET", "/events?after=0", X_Visit=token)
        self.assertEqual((200, [{"type": "letter"}]), (code, seen["events"]))
        self.assertEqual(409, self.ask("POST", "/go/approve", X_Visit=token)[0])        # not its turn
        self.assertEqual(200, self.ask("POST", "/go/send", X_Visit=token)[0])
        self.assertTrue(self.desk.people[token]["story"].gates["send"].is_set())
        self.assertEqual(409, self.ask("POST", "/ask", '{"text":"hello there"}', X_Visit=token)[0])
        self.desk.people[token]["story"].waiting = "attack"
        self.assertEqual(200, self.ask("POST", "/ask", '{"text":"hello there"}', X_Visit=token)[0])
        for bad in ('{"text":"x"}', "nonsense", "[]", '{"text":{"a":1}}', ""):
            self.assertEqual(400, self.ask("POST", "/ask", bad, X_Visit=token)[0], bad)

    def test_strangers_can_not_touch_a_visit_or_reach_anything_else(self):
        self.ask("POST", "/visit")
        self.desk.tick()
        for token in ("", "guess"):
            self.assertEqual(410, self.ask("GET", "/events?after=0", X_Visit=token)[0])
            self.assertEqual(410, self.ask("POST", "/go/send", X_Visit=token)[0])
            self.assertEqual(410, self.ask("POST", "/ask", '{"text":"hello there"}', X_Visit=token)[0])
        for path in ("/../state/round.json", "/state/round.json", "/gate.py", "/api/v1/subjects", "/events?after=-1", "/events"):
            self.assertEqual(404, self.ask("GET", path)[0], path)
        self.assertNotIn("secret-key", json.dumps(self.ask("GET", "/health")[1]))

    def test_other_websites_and_big_requests_are_refused(self):
        self.assertEqual(400, self.ask("POST", "/visit", demo=False)[0])
        self.assertEqual(400, self.ask("POST", "/visit", "x" * 3000)[0])
        self.assertEqual([], self.desk.waiting)

    def test_only_our_own_proxy_may_say_who_is_calling(self):
        self.ask("POST", "/visit", X_Real_IP="1.2.3.4")
        self.assertEqual(["127.0.0.1"], list(self.desk.came))
        self.start(True)
        self.ask("POST", "/visit", X_Real_IP="1.2.3.4")
        self.assertIn("1.2.3.4", self.desk.came)


class VisitTest(unittest.TestCase):
    def visit(self, **change):
        v = gate.Visit("http://nowhere", {"COMPANY": "k"})
        v.ref, v.email = "cust-priya-1", "priya.1@example.com"
        v.look = lambda: None
        v.call = lambda *a: {"answer": "Her number is 98765 43210.", "fromCache": False, "retrievedFromCustomers": ["cust-priya-1"], **change}
        return v

    def wait(self, until):
        end = time.time() + 10
        while not until():
            self.assertLess(time.time(), end)
            time.sleep(.02)

    def test_three_questions_and_not_one_more(self):
        v = self.visit()
        self.assertFalse(v.ask("too early"))
        t = threading.Thread(target=v.questions, args=("before",), daemon=True)
        t.start()
        for i in range(gate.QUESTIONS):
            self.wait(lambda: v.ask(f"question {i}"))
            self.wait(lambda: sum(e["type"] == "reply" for e in v.events) == i + 1)
        t.join(5)
        self.assertFalse(t.is_alive())
        self.assertFalse(v.ask("one more"))
        reply = [e for e in v.events if e["type"] == "reply"][-1]
        self.assertEqual((True, True, 0), (reply["said"], reply["atHand"], reply["left"]))

    def test_a_saved_answer_is_not_called_harmless(self):
        v = self.visit()
        v.asked = 1
        v.answer("before", "same question")
        v.call = lambda *a: {"answer": "Call her.", "fromCache": True, "retrievedFromCustomers": []}
        v.answer("before", "same question")
        self.assertTrue(v.events[-1]["atHand"])

    def test_strangers_see_no_details_of_an_error(self):
        v = self.visit()
        v.tell_it = lambda: (_ for _ in ()).throw(RuntimeError("password=abc"))
        v.play()
        self.assertEqual(["failed", "closed"], [e["type"] for e in v.events])
        self.assertNotIn("abc", json.dumps(v.events))

    def test_who_has_left_does_not_hold_up_the_story(self):
        v = self.visit()
        v.tell_it = lambda: v.pause("send")
        v.left.set()
        v.play()
        self.assertTrue(v.done)
        self.assertEqual("closed", v.events[-1]["type"])


if __name__ == "__main__":
    unittest.main()
