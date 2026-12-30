"""Checks the finished chart (helm template ... > file) before it gets anywhere near a cluster.

    python3 test_chart.py RENDERED.yaml        (run from the project folder)
"""
import re
import sys
import unittest

import yaml

RENDERED = sys.argv.pop() if len(sys.argv) > 1 and sys.argv[-1].endswith(".yaml") else "rendered.yaml"
DOCS = [d for d in yaml.safe_load_all(open(RENDERED)) if d]
COMPOSE = yaml.safe_load(open("docker-compose.yml"))["services"]
PODS = [d for d in DOCS if d["kind"] == "Deployment"]
# 12 GB is 11.2 GiB. Kubernetes itself, Argo CD and the system need about 2.
MEMORY_FOR_US_MI = 9.2 * 1024


def mi(text):
    return int(text[:-2]) * (1024 if text.endswith("Gi") else 1)


def policy(text):
    """What the app may do in the vault, without spaces."""
    return sorted(re.sub(r"\s+", " ", p).strip() for p in re.findall(r'path "[^"]+"\s*\{[^}]*\}', text))


class ChartTest(unittest.TestCase):
    def spec(self, d):
        return d["spec"]["template"]["spec"]

    def test_every_program_is_locked_down(self):
        for d in PODS:
            s = self.spec(d)
            with self.subTest(d["metadata"]["name"]):
                self.assertTrue(s["securityContext"]["runAsNonRoot"])
                self.assertGreater(s["securityContext"]["runAsUser"], 0)
                self.assertFalse(s["automountServiceAccountToken"])
                self.assertFalse(s["enableServiceLinks"])
                for c in s["containers"]:
                    self.assertFalse(c["securityContext"]["allowPrivilegeEscalation"])
                    self.assertTrue(c["securityContext"]["readOnlyRootFilesystem"])
                    self.assertEqual(["ALL"], c["securityContext"]["capabilities"]["drop"])
                    self.assertIn("readinessProbe", c)

    def test_it_fits_into_the_free_server(self):
        total = 0
        for d in PODS:
            for c in self.spec(d)["containers"]:
                r = c["resources"]
                self.assertEqual(r["requests"]["memory"], r["limits"]["memory"], "promised = allowed, or somebody gets killed")
                total += mi(r["limits"]["memory"])
        self.assertLessEqual(total, MEMORY_FOR_US_MI)

    def test_versions_are_pinned_and_the_same_as_on_the_laptop(self):
        images = {d["metadata"]["name"]: self.spec(d)["containers"][0]["image"] for d in PODS}
        for name in ("postgres", "qdrant", "temporal", "openbao"):
            self.assertEqual(COMPOSE[name]["image"], images[name])
        for name, image in images.items():
            self.assertRegex(image, r":[^:/]*\d[^:/]*$", name)

    def test_the_app_may_do_the_same_in_the_vault_as_on_the_laptop(self):
        ours = next(d for d in DOCS if d["kind"] == "ConfigMap")["data"]["openbao.hcl"]
        laptop = COMPOSE["openbao"]["environment"]["BAO_LOCAL_CONFIG"]
        self.assertGreater(len(policy(ours)), 4)
        self.assertEqual(policy(laptop), policy(ours))
        self.assertIn("forgetops-dev-root", laptop)
        self.assertNotIn("auth/token/create", ours)       # no root token in the cluster

    def test_every_disk_survives_a_mistake_in_git(self):
        claims = {(d["metadata"]["namespace"], d["metadata"]["name"]): d for d in DOCS if d["kind"] == "PersistentVolumeClaim"}
        for d in claims.values():
            self.assertEqual("Prune=false,Delete=false", d["metadata"]["annotations"]["argocd.argoproj.io/sync-options"])
        for d in PODS:
            for v in self.spec(d)["volumes"]:
                if "persistentVolumeClaim" in v:
                    self.assertIn((d["metadata"]["namespace"], v["persistentVolumeClaim"]["claimName"]), claims)
                    self.assertEqual("Recreate", d["spec"]["strategy"]["type"])

    def test_nothing_secret_and_nothing_with_rights(self):
        self.assertEqual(set(), {d["kind"] for d in DOCS} -
                         {"Deployment", "Service", "ConfigMap", "PersistentVolumeClaim", "NetworkPolicy"})
        for d in PODS:
            for c in self.spec(d)["containers"]:
                for e in c.get("env", []):
                    if re.search("PASSWORD|SECRET|TOKEN|PEPPER|_KEY", e["name"]):
                        self.assertNotIn("value", e, e["name"])

    def test_only_the_model_download_may_use_the_internet(self):
        for d in (d for d in DOCS if d["kind"] == "NetworkPolicy"):
            for rule in d["spec"].get("egress", []):
                for to in rule.get("to", []):
                    if to.get("ipBlock", {}).get("cidr") == "0.0.0.0/0":
                        self.assertEqual({"app": "ollama"}, d["spec"]["podSelector"]["matchLabels"])


if __name__ == "__main__":
    unittest.main()
