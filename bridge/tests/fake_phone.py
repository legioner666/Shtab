"""Імітація команд Android для test_phone.py. Стан — у JSON-файлі FAKE_PHONE."""
import base64, gzip, json, os, re, struct, sys

F = os.environ["FAKE_PHONE"]
st = json.load(open(F))
cmd = sys.argv[2]


def done(out=""):
    json.dump(st, open(F, "w"))
    sys.stdout.write(out)
    sys.exit(0)


if st.get("dead"):
    sys.exit("Server is not running")
if cmd == "id":
    done("uid=2000(shell)")
if cmd.startswith("monkey"):
    st["front"] = st.get("redirect") or re.search(r"-p (\S+)", cmd)[1]
    done()
if cmd.startswith("dumpsys"):
    f = st["front"]
    focus = st.get("focus") or f"{f}/{f}.Main"
    seen = [f"{f}/{f}.Main", "com.android.systemui.ImageWallpaper", "StatusBar"] + st.get("extra", [])
    done(f"  mCurrentFocus=null\n  mCurrentFocus=Window{{1a u0 {focus}}}\n  mFocusedApp=ActivityRecord{{2b u0 {f}/.Main t5}}\n====\n"
         + "\n".join(f"  Window #{i} Window{{{i}c u0 {n}}}:" for i, n in enumerate(seen)) + "\n")
if cmd.startswith("pm list packages"):
    done("".join(f"package:{p}\n" for p in ("org.demo.app", "com.other.app", "pl.pkobp.iko")))
if "uiautomator" in cmd:
    done(st["ui"].replace("PKG", st["front"]) if st.get("ui") else "")
if cmd.startswith("screencap"):
    raw = struct.pack("<IIII", 8, 6, 1, 1) + bytes((10, 20, 30, 255)) * 48
    done(base64.encodebytes(gzip.compress(raw)).decode())
if cmd.startswith("wm size"):
    done("Physical size: 1000x2000\n")
if cmd.startswith("input"):
    st.setdefault("inputs", []).append([st["front"], cmd])
    done()
sys.exit("unknown command: " + cmd)
