import os
import subprocess
import sys
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
from free_check import problems  # noqa: E402


def r(kind, name="x", **values):
    return {"mode": "managed", "type": kind, "address": f"{kind}.{name}", "values": values}


def server(ocpus=2, memory=12, boot=50, shape="VM.Standard.A1.Flex", name="x"):
    return r("oci_core_instance", name, shape=shape, shape_config=[{"ocpus": ocpus, "memory_in_gbs": memory}],
             source_details=[{"boot_volume_size_in_gbs": boot}])


def plan(*rs, children=()):
    return {"planned_values": {"root_module": {"resources": list(rs), "child_modules": list(children)}}}


OURS = [server(), r("oci_core_volume", size_in_gbs="100", vpus_per_gb="10"), r("oci_core_vcn"),
        r("oci_kms_vault", vault_type="DEFAULT"), r("oci_kms_key", protection_mode="SOFTWARE")]


class FreeCheckTest(unittest.TestCase):
    def says(self, text, *rs, **kw):
        found = problems(plan(*rs, **kw))
        self.assertTrue(any(text in p for p in found), found)

    def test_our_server_is_free(self):
        self.assertEqual([], problems(plan(*OURS)))

    def test_exactly_the_limit_is_free(self):
        self.assertEqual([], problems(plan(server(boot=100), r("oci_core_volume", size_in_gbs="100"))))

    def test_a_little_more_is_not(self):
        self.says("4 OCPUs", server(ocpus=4))
        self.says("24 GB of memory", server(memory=24))
        self.says("201 GB of disk", server(), r("oci_core_volume", size_in_gbs="151"))

    def test_two_servers_count_together(self):
        self.says("4 OCPUs", server(name="a"), server(name="b"))

    def test_a_module_can_not_hide_anything(self):
        self.says("4 OCPUs", server(), children=[{"resources": [], "child_modules": [{"resources": [server()]}]}])

    def test_what_it_does_not_know_it_refuses(self):
        self.says("I don't know", r("oci_core_nat_gateway"))
        self.says("not written down", server(memory=None))
        self.says("not written down", r("oci_core_volume"))

    def test_expensive_kinds(self):
        self.says("not the free one", server(shape="VM.Standard.E5.Flex"))
        self.says("costs money", r("oci_kms_vault", vault_type="VIRTUAL_PRIVATE"))
        self.says("software-protected", r("oci_kms_key", protection_mode="HSM"))
        self.says("faster disk", r("oci_core_volume", size_in_gbs="50", vpus_per_gb="20"))
        self.says("expensive", r("oci_core_volume", size_in_gbs="50", autotune_policies=[{"max_vpus_per_gb": "50"}]))

    def test_nothing_or_nonsense_is_refused(self):
        self.assertTrue(problems({}))
        script = os.path.join(os.path.dirname(__file__), "..", "free_check.py")
        for text in ("", "[]", "not json", '{"planned_values": null}'):
            done = subprocess.run([sys.executable, script], input=text, text=True, capture_output=True)
            self.assertEqual(1, done.returncode, text)
            self.assertIn("REFUSED", done.stdout, text)


if __name__ == "__main__":
    unittest.main()
