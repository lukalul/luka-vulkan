#!/usr/bin/env python3
"""Generate the compact legacy-name mapping table the compat host uses at runtime.

Sources:
  * Fabric Loom layered tiny v2 mapping for 1.8.9 (columns: official, intermediary, named/MCP)
  * Legacy-Connector notch.txt for 1.8.9 (official -> SRG member names)  [optional 3rd argument]

Output (UTF-8 TSV):
  C <official> <intermediary> <named>
  F <ownerIntermediary> <officialName> <intermName> <namedName> <officialDesc> <intermDesc> <namedDesc> <srgName or ->
  M ... same
Members that have no MCP readable name (named == intermediary in the tiny file) use their SRG name in the named column,
matching how overlay remappers fall back to SRG for unmapped members.
"""
import sys
from pathlib import Path

src = Path(sys.argv[1])
dst = Path(sys.argv[2])
notch = Path(sys.argv[3]) if len(sys.argv) > 3 else None

classes = []          # (official, intermediary, named)
members = []          # (kind, ownerOfficial, officialName, officialDesc, intermName, namedName)

cur = None
for raw in src.read_text(encoding="utf-8").splitlines():
    if not raw or raw.startswith("c\t"):
        if raw.startswith("c\t"):
            p = raw.split("\t")
            if len(p) >= 4:
                cur = {"official": p[1], "intermediary": p[2], "named": p[3]}
                classes.append((p[1], p[2], p[3]))
            else:
                cur = None
        continue
    if raw.startswith("\t\t") or raw.startswith("\t\t\t"):
        continue
    if raw.startswith("\tf\t") or raw.startswith("\tm\t"):
        p = raw.split("\t")
        if len(p) >= 6 and cur is not None:
            members.append((p[1], cur["official"], p[3], p[2], p[4], p[5]))

# official -> SRG member names from notch.txt
srg = {}
if notch and notch.is_file():
    for raw in notch.read_text(encoding="utf-8", errors="replace").splitlines():
        if raw.startswith("F "):
            p = raw.split()
            if len(p) >= 5:
                srg[("f", p[1], p[2], p[4])] = p[3]
        elif raw.startswith("M "):
            p = raw.split()
            if len(p) >= 5:
                srg[("m", p[1], p[2], p[3])] = p[4]

off2int = {}
off2named = {}
for o, i, n in classes:
    off2int[o] = i
    off2named[o] = n

def desc_names(desc, cmap):
    out = []
    i = 0
    while i < len(desc):
        c = desc[i]
        if c == "L":
            j = desc.find(";", i)
            if j < 0:
                return None
            name = desc[i + 1:j]
            out.append("L" + cmap.get(name, name) + ";")
            i = j + 1
        else:
            out.append(c)
            i += 1
    return "".join(out)

by_class = {}
for o, i, n in classes:
    by_class.setdefault(o, (i, n))

out = ["# astatine compat legacy mapping 1.8.9 (official, intermediary, named/MCP, srg)"]
for o, i, n in classes:
    out.append("C\t%s\t%s\t%s" % (o, i, n))

srg_hits = 0
for kind, owner_off, name_off, desc_off, name_int, name_named in members:
    cls = by_class.get(owner_off)
    if cls is None:
        continue
    owner_int, owner_named = cls
    d_int = desc_names(desc_off, off2int)
    d_named = desc_names(desc_off, off2named)
    if d_int is None or d_named is None:
        continue
    srg_name = srg.get((kind, owner_off, name_off, desc_off))
    if srg_name:
        srg_hits += 1
    named_effective = name_named
    if (name_named == name_int or not name_named) and srg_name:
        named_effective = srg_name
    out.append("%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s" % (
        kind.upper(), owner_int, name_off, name_int, named_effective, desc_off, d_int, d_named, srg_name or "-"))

dst.parent.mkdir(parents=True, exist_ok=True)
dst.write_text("\n".join(out) + "\n", encoding="utf-8")
print("classes", len(classes), "members", len(members), "srg hits", srg_hits, "->", dst, dst.stat().st_size)
