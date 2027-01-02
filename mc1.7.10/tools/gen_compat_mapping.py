#!/usr/bin/env python3
"""Generate the compact legacy-name mapping table for the compat host (1.7.10 / 1.8.9).

Sources: Fabric Loom layered tiny v2 mapping (official, intermediary, named/MCP) and the MCP
joined.srg (official -> SRG member names).  Output columns:
  C <official> <intermediary> <named>
  F/M <ownerIntermediary> <officialName> <intermName> <namedName> <officialDesc> <intermDesc> <namedDesc> <srgName or ->
"""
import sys
import zipfile
from pathlib import Path

tiny = Path(sys.argv[1])
dst = Path(sys.argv[2])
srg_path = Path(sys.argv[3]) if len(sys.argv) > 3 else None
version = sys.argv[4] if len(sys.argv) > 4 else "?"

classes = []
members = []
cur = None
for raw in tiny.read_text(encoding="utf-8").splitlines():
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

# official -> SRG names from joined.srg (FD: owner/name srg ; MD: owner/name (desc) srgOwner/srgName (srgDesc))
srg_f = {}
srg_m = {}
if srg_path and srg_path.is_file():
    data = srg_path.read_bytes()
    if data[:2] == b"PK":
        zf = zipfile.ZipFile(srg_path)
        text = zf.read("joined.srg").decode("utf-8", "replace")
    else:
        text = data.decode("utf-8", "replace")
    for raw in text.splitlines():
        p = raw.split()
        if not p:
            continue
        if p[0] == "FD:" and len(p) >= 3:
            owner, _, name = p[1].rpartition("/")
            srg = p[2].rpartition("/")[2]
            srg_f[(owner, name)] = srg
        elif p[0] == "MD:" and len(p) >= 5:
            owner, _, name = p[1].rpartition("/")
            desc = p[2]
            srg = p[3].rpartition("/")[2]
            srg_m[(owner, name, desc)] = srg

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

out = ["# astatine compat legacy mapping %s (official, intermediary, named/MCP, srg)" % version]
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
    if kind == "f":
        srg_name = srg_f.get((owner_off, name_off))
    else:
        srg_name = srg_m.get((owner_off, name_off, desc_off))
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
