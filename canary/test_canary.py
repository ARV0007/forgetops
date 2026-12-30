"""Tests for the testers: python3 -B canary/test_canary.py"""
import base64
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import canary  # noqa: E402
from check_map import problems  # noqa: E402


class SearchTest(unittest.TestCase):
    def setUp(self):
        self.her = canary.Person("Canary", "1")

    def test_finds_her_in_every_disguise(self):
        text = f"xx {self.her.name}, {self.her.phone}"
        for data in (text.encode(), text.upper().encode(), text.encode("utf-16-le"), text.encode().hex().encode(),
                     base64.b64encode(text.encode()), base64.b64encode(b"." + text.encode()),
                     base64.b64encode(b".." + text.encode()), base64.urlsafe_b64encode(text.encode())):
            self.assertIn("name", canary.hits(data, self.her), data)
            self.assertIn("phone", canary.hits(data, self.her), data)

    def test_finds_the_phone_number_however_it_is_written(self):
        digits = "".join(c for c in self.her.phone if c.isdigit())[-10:]
        for form in (digits, f"0{digits}", f"+91-{digits[:5]}-{digits[5:]}", f"{digits[:5]} {digits[5:]}"):
            self.assertIn("phone", canary.hits(form.encode(), self.her), form)

    def test_does_not_mistake_others_for_her(self):
        other = canary.Person("Neighbour", "1")
        text = f"{other.name} {other.phone} {other.email} {other.street} Canary"
        self.assertEqual({}, canary.hits(text.encode(), self.her))

    def test_says_in_which_column_she_is(self):
        dump = (f"COPY public.chat (id, content, raw) FROM stdin;\n1\thello\t\\\\x00\n2\tI am {self.her.name}\t\\\\x"
                f"{self.her.email.encode().hex()}\n\\.\nselect 1;\n").encode()
        self.assertEqual({("chat", "content"), ("chat", "raw")}, canary.columns_with(dump, self.her))


class MapTest(unittest.TestCase):
    COLUMNS = {"chat": {"id", "content", "customer"}}
    GOOD = {"chat": {"forgotten": "store:chats", "personal": ["content"], "linked": ["customer"], "harmless": ["id"]}}

    def check(self, columns=None, tables=None):
        return " | ".join(problems(columns or self.COLUMNS, {"chats"}, tables or self.GOOD))

    def chat(self, **changes):
        return {"chat": {**self.GOOD["chat"], **changes}}

    def test_a_complete_map_is_fine(self):
        self.assertEqual("", self.check())

    def test_new_tables_and_columns_are_noticed(self):
        self.assertIn("New table export", self.check({**self.COLUMNS, "export": {"id"}}))
        self.assertIn("New column chat.email", self.check({"chat": self.COLUMNS["chat"] | {"email"}}))

    def test_what_is_gone_must_leave_the_map(self):
        self.assertIn("not in the database", self.check({"chat": {"id", "content"}}))

    def test_personal_data_needs_a_store_that_exists(self):
        self.assertIn("no store named", self.check(tables=self.chat(forgotten="store:nowhere")))
        self.assertIn("no store that forgets it", self.check(tables=self.chat(forgotten="kept: because we like to have it")))

    def test_calling_something_harmless_needs_a_reason_if_it_sounds_personal(self):
        tables = self.chat(personal=[], harmless=["id", "content"])
        self.assertIn("sounds personal", self.check(tables=tables))
        tables["chat"]["remarks"] = {"content": "a constant"}
        self.assertEqual("", self.check(tables=tables))

    def test_keeping_something_needs_a_reason(self):
        self.assertIn("Say why", self.check({"chat": {"customer"}}, {"chat": {"forgotten": "kept:", "linked": ["customer"]}}))


if __name__ == "__main__":
    unittest.main()
