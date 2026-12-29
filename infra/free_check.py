#!/usr/bin/env python3
"""Reads a finished plan (tofu show -json) and says no if anything in it could cost money.

    tofu show -json plan.out | python3 free_check.py

The variables already have limits. This looks at the result instead, so a new resource somebody adds later,
or a number written straight into a .tf file, is caught too. What it doesn't know, it refuses.
"""
import json
import sys

FREE = {  # nothing to pay for, whatever they contain
    "oci_identity_compartment", "oci_identity_dynamic_group", "oci_identity_policy",
    "oci_core_vcn", "oci_core_internet_gateway", "oci_core_route_table", "oci_core_subnet",
    "oci_core_default_security_list", "oci_core_security_list", "oci_core_volume_attachment",
    "oci_budget_budget", "oci_budget_alert_rule",
}
LIMITED = {"oci_core_instance", "oci_core_volume", "oci_kms_vault", "oci_kms_key"}
MAX_OCPUS, MAX_MEMORY_GB, MAX_DISK_GB, MAX_VCNS = 2, 12, 200, 2


def resources(module):
    yield from (r for r in module.get("resources", []) if r.get("mode") == "managed")
    for child in module.get("child_modules", []):
        yield from resources(child)


def first(block):
    return (block or [{}])[0]


def problems(plan):
    found = []
    everything = list(resources(plan.get("planned_values", {}).get("root_module", {})))
    if not everything:
        return ["the plan is empty or not a plan"]
    ocpus = memory = disk = vcns = 0
    for r in everything:
        kind, name, v = r["type"], r["address"], r.get("values", {})
        if kind not in FREE | LIMITED:
            found.append(f"{name}: I don't know whether {kind} is free")
        elif kind == "oci_core_instance":
            shape, source = first(v.get("shape_config")), first(v.get("source_details"))
            sizes = (shape.get("ocpus"), shape.get("memory_in_gbs"), source.get("boot_volume_size_in_gbs"))
            if v.get("shape") != "VM.Standard.A1.Flex":
                found.append(f"{name}: shape {v.get('shape')} is not the free one")
            if None in sizes:
                found.append(f"{name}: cores, memory or disk size are not written down")
            else:
                ocpus, memory, disk = ocpus + float(sizes[0]), memory + float(sizes[1]), disk + float(sizes[2])
        elif kind == "oci_core_volume":
            if v.get("size_in_gbs") is None:
                found.append(f"{name}: size is not written down")
            else:
                disk += float(v["size_in_gbs"])
            if float(v.get("vpus_per_gb") or 10) > 10:
                found.append(f"{name}: a faster disk than the free one")
            if first(v.get("autotune_policies")):
                found.append(f"{name}: a disk that makes itself faster also makes itself expensive")
        elif kind == "oci_kms_vault" and v.get("vault_type") != "DEFAULT":
            found.append(f"{name}: vault type {v.get('vault_type')} costs money")
        elif kind == "oci_kms_key" and v.get("protection_mode") != "SOFTWARE":
            found.append(f"{name}: only software-protected keys are free without a limit")
        vcns += kind == "oci_core_vcn"
    for what, have, limit in (("OCPUs", ocpus, MAX_OCPUS), ("GB of memory", memory, MAX_MEMORY_GB),
                              ("GB of disk", disk, MAX_DISK_GB), ("networks", vcns, MAX_VCNS)):
        if have > limit:
            found.append(f"{have:g} {what} in total; free are {limit}")
    return found


if __name__ == "__main__":
    try:
        trouble = problems(json.load(sys.stdin))
    except (ValueError, KeyError, TypeError, AttributeError) as e:
        trouble = [f"can't read this plan ({type(e).__name__})"]
    for t in trouble:
        print(f"COSTS MONEY? {t}")
    print("REFUSED: this plan is not certainly free." if trouble else
          "FREE: everything in this plan is inside Oracle's Always Free limits (as of 29 Dec 2026).")
    sys.exit(1 if trouble else 0)
