"""Print per-test skip reasons and the overall totals from every module's
target/surefire-reports.

Surefire 2.x records @Ignore / assumption skips without a message, so for those
the matching @Ignore line (or the Assume call) from the test source is printed.
A class-level @Ignore is reported by surefire as a testcase whose name equals
its classname. A per-run nonce is printed with the totals so
.travis/wait-for-log.sh can tell this run's archived log from a previous run.
"""
import glob
import os
import re
import sys
import uuid
import xml.etree.ElementTree as ET

# Why an exception that an assumeNoException(e) skip swallows is expected here.
CONTEXT = {
    "NPN not on classpath": "upstream's pom puts Jetty alpn-boot, not npn-boot, on the surefire "
    "bootclasspath (argLine.bootcp); npn-boot is used only with -Dforcenpn=true (pom.xml profile "
    "'forcenpn'), so upstream's own default build skips these NPN tests and runs the ALPN ones",
}


def thrown_message(lines, start, end):
    """The message of the exception the test throws itself before assumeNoException(e)."""
    for line in lines[start:end]:
        m = re.search(r'new\s+\w*Exception\(\s*"([^"]+)"', line)
        if m:
            note = CONTEXT.get(m.group(1))
            return " -- swallowed exception: %s%s" % (m.group(1), " (%s)" % note if note else "")
    return ""


def read_source(module, classname):
    rel = classname.split("$")[0].replace(".", "/") + ".java"
    for root in ("src/test/java", "src/main/java"):
        path = os.path.join(module, root, rel)
        try:
            with open(path, encoding="utf-8", errors="replace") as f:
                return path, f.readlines()
        except OSError:
            continue
    return rel, None


def ignore_near(lines, i, path):
    for j in range(max(0, i - 5), i):
        if "@Ignore" in lines[j]:
            return "%s at %s:%d" % (lines[j].strip(), path, j + 1)
    return None


def class_reason(lines, simple, path):
    for i, line in enumerate(lines):
        if re.search(r"\bclass\s+%s\b" % re.escape(simple), line):
            found = ignore_near(lines, i, path)
            if found:
                return "whole class disabled upstream by %s" % found
    for i, line in enumerate(lines):
        if re.search(r"assume", line, re.IGNORECASE) and "import" not in line:
            return "assumption not met: %s at %s:%d" % (line.strip(), path, i + 1)
    return None


def method_reason(module, classname, name, depth=0):
    """Find the skipped method in the class or, when it is inherited, in its
    superclasses from the same package (e.g. AbstractByteBufTest)."""
    path, lines = read_source(module, classname)
    if lines is None or depth > 5:
        return None
    for i, line in enumerate(lines):
        if re.search(r"\bvoid\s+%s\s*\(" % re.escape(name), line):
            found = ignore_near(lines, i, path)
            if found:
                return "disabled upstream by %s" % found
            for k, body in enumerate(lines[i + 1:i + 40]):
                if re.search(r"assume", body, re.IGNORECASE):
                    extra = thrown_message(lines, i + 1, i + 1 + k) if "assumeNoException" in body else ""
                    return "assumption not met: %s at %s:%d%s" % (body.strip(), path, i + 2 + k, extra)
            return None
    simple = classname.split(".")[-1].split("$")[-1]
    for line in lines:
        m = re.search(r"\bclass\s+%s\b.*?\bextends\s+(\w+)" % re.escape(simple), line)
        if m:
            parent = classname.rsplit(".", 1)[0] + "." + m.group(1)
            return method_reason(module, parent, name, depth + 1)
    return None


def source_reason(module, classname, method):
    path, lines = read_source(module, classname)
    if lines is None:
        return None
    simple = classname.split(".")[-1].split("$")[-1]
    name = re.sub(r"\[.*$", "", method or "")
    if name and name not in (classname, simple):
        found = method_reason(module, classname, name)
        if found:
            return found
    return class_reason(lines, simple, path)


tests = failures = errors = skipped = 0
skips = []
failed = []
per_module = {}
passed_keys = set()
for path in sorted(glob.glob("**/target/surefire-reports/TEST-*.xml", recursive=True)):
    module = path.split("/target/surefire-reports/")[0]
    root = ET.parse(path).getroot()
    t = int(root.get("tests", 0))
    f_ = int(root.get("failures", 0))
    e = int(root.get("errors", 0))
    s = int(root.get("skipped", 0))
    tests += t
    failures += f_
    errors += e
    skipped += s
    m = per_module.setdefault(module, [0, 0, 0, 0])
    m[0] += t
    m[1] += f_
    m[2] += e
    m[3] += s
    for case in root.iter("testcase"):
        for kind in ("failure", "error"):
            bad = case.find(kind)
            if bad is not None:
                failed.append("%s.%s: %s %s" % (case.get("classname"), case.get("name"), kind.upper(),
                                                (bad.get("message") or bad.get("type") or "").strip()[:300]))
        key = (module, case.get("classname"), case.get("name"))
        sk = case.find("skipped")
        if sk is None:
            if case.find("failure") is None and case.find("error") is None:
                passed_keys.add(key)
            continue
        message = (sk.get("message") or "").strip()
        if not message:
            message = source_reason(module, case.get("classname", ""), case.get("name", "")) or "(no message)"
        skips.append((message, "%s.%s" % (case.get("classname").split(".")[-1], case.get("name")), key))

# A test skipped in one pass but run and passed in another (JdkSslEngineTest's NPN
# tests: skipped in the default ALPN pass, run in the -Dforcenpn=true pass) is
# counted once, as passed.
rerun = sorted("%s.%s" % (k[1].split(".")[-1], k[2]) for _, _, k in skips if k in passed_keys)
for _, _, k in skips:
    if k in passed_keys:
        tests -= 1
        skipped -= 1
        per_module[k[0]][0] -= 1
        per_module[k[0]][3] -= 1
skips = [(m, n) for m, n, k in skips if k not in passed_keys]

nonce = uuid.uuid4().hex[:12]
with open("/tmp/seal-log-nonce", "w") as f:
    f.write(nonce)

print("Per-module surefire results:")
for module in sorted(per_module):
    t, f_, e, s = per_module[module]
    print("  %-28s tests=%d passed=%d failures=%d errors=%d skipped=%d" % (module, t, t - f_ - e - s, f_, e, s))
print("Skipped in the default (alpn-boot) pass, then run and passed in the -Dforcenpn=true (npn-boot) pass (%d): %s"
      % (len(rerun), ", ".join(rerun)))
print("Failed tests (%d):" % len(failed))
for line in failed:
    print("  FAILED " + line)
print("Skipped tests (%d), one line per reason:" % len(skips))
by_reason = {}
for message, name in skips:
    by_reason.setdefault(message, []).append(name)
for message in sorted(by_reason):
    names = sorted(set(by_reason[message]))
    print("  SKIPPED x%d [%s] reason: %s" % (len(by_reason[message]), ", ".join(names), message))
print("Surefire totals: tests=%d passed=%d failures=%d errors=%d skipped=%d (run %s)"
      % (tests, tests - failures - errors - skipped, failures, errors, skipped, nonce))
sys.exit(0 if tests > 0 and failures == 0 and errors == 0 else 1)
