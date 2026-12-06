#!/usr/bin/env python3
"""Release check on a built (remapped) jar: every concrete class must implement every abstract method of its
interfaces somewhere in its own hierarchy. Catches an interface method named like a Minecraft method (getBlockPos,
getLevel, tick, ...): in dev the Minecraft superclass satisfies it, in the remapped jar the Minecraft method has an
intermediary name (method_11016) and the class is left with an abstract method -> AbstractMethodError at runtime.

Classes outside the jar (Minecraft, libraries) are treated as providing nothing, which is exactly the remapped case.
Usage: tools/check_remap.py <jar> [<jar> ...]   (exit 1 when something is missing)
"""
import struct, sys, zipfile

ACC_INTERFACE, ACC_ABSTRACT = 0x0200, 0x0400


def parse(data):
    pos = 10
    count = struct.unpack(">H", data[8:10])[0]
    pool = [None] * count
    i = 1
    while i < count:
        tag = data[pos]
        if tag == 1:
            n = struct.unpack(">H", data[pos + 1:pos + 3])[0]
            pool[i] = data[pos + 3:pos + 3 + n].decode("utf-8", "replace")
            pos += 3 + n
        elif tag in (7, 8, 16, 19, 20):
            pool[i] = ("ref", struct.unpack(">H", data[pos + 1:pos + 3])[0])
            pos += 3
        elif tag == 15:
            pos += 4
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            pos += 5
        elif tag in (5, 6):
            pos += 9
            i += 1
        else:
            raise ValueError("bad tag %d" % tag)
        i += 1

    def cls(idx):
        return pool[pool[idx][1]] if idx else None

    access, this, sup = struct.unpack(">HHH", data[pos:pos + 6])
    pos += 6
    n = struct.unpack(">H", data[pos:pos + 2])[0]
    pos += 2
    interfaces = [cls(struct.unpack(">H", data[pos + 2 * k:pos + 2 * k + 2])[0]) for k in range(n)]
    pos += 2 * n

    def members(pos):
        out = []
        n = struct.unpack(">H", data[pos:pos + 2])[0]
        pos += 2
        for _ in range(n):
            acc, name, desc, attrs = struct.unpack(">HHHH", data[pos:pos + 8])
            pos += 8
            for _ in range(attrs):
                length = struct.unpack(">I", data[pos + 2:pos + 6])[0]
                pos += 6 + length
            out.append((acc, pool[name], pool[desc]))
        return out, pos

    _, pos = members(pos)  # fields
    methods, pos = members(pos)
    return {"name": cls(this), "super": cls(sup), "access": access, "interfaces": interfaces, "methods": methods}


def check(jar):
    classes = {}
    with zipfile.ZipFile(jar) as z:
        for entry in z.namelist():
            if entry.endswith(".class") and not entry.startswith("META-INF/"):
                c = parse(z.read(entry))
                classes[c["name"]] = c

    def concrete_methods(name):
        """Name+descriptor of every non-abstract method on name's own superclass chain (inside the jar)."""
        out = set()
        while name in classes:
            c = classes[name]
            out |= {(m[1], m[2].split(")")[0]) for m in c["methods"] if not m[0] & ACC_ABSTRACT}
            name = c["super"]
        return out

    def interfaces_of(name, seen=None):
        seen = set() if seen is None else seen
        while name in classes:
            for i in classes[name]["interfaces"]:
                if i not in seen:
                    seen.add(i)
                    interfaces_of(i, seen)
            name = classes[name]["super"]
        return seen

    def defaults(ifaces):
        out = set()
        for i in ifaces:
            if i in classes:
                out |= {(m[1], m[2].split(")")[0]) for m in classes[i]["methods"] if not m[0] & ACC_ABSTRACT}
        return out

    problems = []
    for name, c in sorted(classes.items()):
        if c["access"] & (ACC_INTERFACE | ACC_ABSTRACT):
            continue
        ifaces = interfaces_of(name)
        have = concrete_methods(name) | defaults(ifaces)
        for i in sorted(ifaces):
            if i not in classes:
                continue  # an interface from Minecraft or a library: its methods are remapped consistently
            for acc, mname, desc in classes[i]["methods"]:
                if acc & ACC_ABSTRACT and (mname, desc.split(")")[0]) not in have:
                    problems.append("%s: %s.%s%s is not implemented" % (name, i, mname, desc))
    return problems


if __name__ == "__main__":
    bad = False
    for jar in sys.argv[1:]:
        problems = check(jar)
        print("%s: %s" % (jar, "OK" if not problems else "%d missing" % len(problems)))
        for p in problems:
            print("  " + p)
        bad |= bool(problems)
    sys.exit(1 if bad else 0)
