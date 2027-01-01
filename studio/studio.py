"""Відеостудія: одна серія на 60 секунд повністю на цьому ПК — сценарій, голос, малюнки, монтаж. Без хмари й без ключів.

python studio.py            зробити всі серії з episodes/ і чекати змін
python studio.py --once     зробити й вийти
Серія — це папка episodes/<назва>/idea.json. Поправ script.json (текст, малюнок, seed) — переробиться лише змінене.
"""
import argparse, contextlib, hashlib, json, math, os, re, shutil, socket, subprocess, sys, time, traceback, urllib.request, zipfile

ROOT = os.path.dirname(os.path.abspath(__file__))
WIN = os.name == "nt"
W, H, FPS, RATE = 1080, 1920, 30, 48000
TARGET = (57.0, 60.0)
HF = "https://huggingface.co/"
GH = "https://github.com/"
AI = os.path.dirname(ROOT)          # поруч уже стоїть «мозок»: llama/, models/, setup/brain-config.txt
BRAIN = os.path.join(AI, "models", "Qwen4-35B-A3B-UD-IQ4_XS-00001-of-00002.gguf")
SD = GH + "leejet/stable-diffusion.cpp/releases/download/master-995-fd21ecf/"
MODELS = {
    "eyes.gguf": HF + "unsloth/Qwen4-35B-A3B-GGUF/resolve/main/mmproj-F16.gguf",
    "painter.gguf": HF + "leejet/Z-Image-Turbo-GGUF/resolve/main/z_image_turbo-Q8_0.gguf",
    "painter_text.gguf": HF + "unsloth/Qwen3-4B-Instruct-2507-GGUF/resolve/main/Qwen3-4B-Instruct-2507-Q8_0.gguf",
    "painter_vae.safetensors": HF + "Comfy-Org/z_image_turbo/resolve/main/split_files/vae/ae.safetensors",
    "voice.onnx": GH + "thewh1teagle/kokoro-onnx/releases/download/model-files-v1.0/kokoro-v1.0.onnx",
    "voices.bin": GH + "thewh1teagle/kokoro-onnx/releases/download/model-files-v1.0/voices-v1.0.bin",
}
TOOLS = {       # спершу CUDA, а якщо не запуститься — Vulkan
    "sd_cuda": [SD + "sd-master-fd21ecf-bin-win-cuda12-x64.zip", SD + "cudart-sd-bin-win-cu12-x64.zip"],
    "sd_vulkan": [SD + "sd-master-fd21ecf-bin-win-vulkan-x64.zip"],
}
STYLE = ("Simple 2D cartoon illustration, thick clean black outlines, flat muted colors, minimal shading, big expressive eyes, "
         "cinematic night lighting, vertical composition, plain background, no text, no letters, no watermark.")
SOUNDS = ["none", "buzz", "tick", "knock", "rain", "heartbeat", "click"]


def say(text):
    line = f"{time.strftime('%H:%M:%S')}  {text}"
    print(line, flush=True)
    with open(os.path.join(ROOT, "studio.log"), "a", encoding="utf-8") as f:
        f.write(line + "\n")


def load(path, default=None):
    try:
        with open(path, encoding="utf-8-sig") as f:
            return json.load(f)
    except FileNotFoundError:
        return default


def save(path, obj):
    with open(path + ".tmp", "w", encoding="utf-8") as f:
        json.dump(obj, f, ensure_ascii=False, indent=1)
    os.replace(path + ".tmp", path)


def digest(*parts):
    return hashlib.sha256(json.dumps(parts, ensure_ascii=False, sort_keys=True).encode()).hexdigest()[:16]


# ---------- завантаження ----------
def fetch(url, path):
    """Докачує після обриву; готовим файл стає лише цілим."""
    if os.path.exists(path):
        return
    os.makedirs(os.path.dirname(path), exist_ok=True)
    say(f"Завантажую {os.path.basename(path)}")
    for attempt in range(8):
        done = subprocess.run(["curl", "-fL", "--retry", "5", "-C", "-", "-#", "-o", path + ".part", url]).returncode
        if done == 0:
            os.replace(path + ".part", path)
            return
        time.sleep(5 * (attempt + 1))
    raise RuntimeError(f"не завантажилось: {url}. Запусти команду ще раз, продовжить з того самого місця")


def painter():
    """Робоча збірка: перевірена запуском на цій відеокарті."""
    name = "sd-cli" + (".exe" if WIN else "")
    own = os.environ.get("STUDIO_SD")
    if own:
        return own
    remembered = load(os.path.join(ROOT, "tools", "chosen.json"), {})
    for flavor in [remembered["sd"]] if "sd" in remembered else ["sd_cuda", "sd_vulkan"]:
        folder = os.path.join(ROOT, "tools", flavor)
        if not os.path.exists(os.path.join(folder, "ready")):
            for url in TOOLS[flavor]:
                z = os.path.join(ROOT, "downloads", flavor + "_" + url.rsplit("/", 1)[1])
                fetch(url, z)
                with zipfile.ZipFile(z) as f:
                    f.extractall(folder)
                os.remove(z)
            open(os.path.join(folder, "ready"), "w").close()
        found = [os.path.join(d, name) for d, _, files in os.walk(folder) if name in files]
        if found:
            try:
                r = subprocess.run([found[0], "--version"], capture_output=True, timeout=120, cwd=os.path.dirname(found[0]))
                if r.returncode == 0:
                    return found[0]
                say(f"{flavor} не запускається (код {r.returncode}), пробую інший варіант")
            except (OSError, subprocess.TimeoutExpired) as e:
                say(f"{flavor} не запускається: {e}")
    raise RuntimeError(f"жодна збірка {name} не запустилась. Можливо, її блокує захист Windows")


def choose(path):
    p = os.path.join(ROOT, "tools", "chosen.json")
    d = load(p, {})
    for flavor in ("sd_cuda", "sd_vulkan"):
        if os.sep + flavor + os.sep in path:
            d["sd"] = flavor
            save(p, d)


def other():
    """Після збою на відеокарті пробуємо Vulkan. True — є що пробувати."""
    p = os.path.join(ROOT, "tools", "chosen.json")
    d = load(p, {})
    if not WIN or d.get("sd") == "sd_vulkan":
        return False
    d["sd"] = "sd_vulkan"
    save(p, d)
    say("Малюнки: CUDA не впоралась, переходжу на Vulkan")
    return True


def model(name):
    path = os.path.join(ROOT, "models", name)
    fetch(MODELS[name], path)
    return path


# ---------- місцева мовна модель ----------
def busy(port):
    with contextlib.closing(socket.socket()) as s:
        s.settimeout(1)
        return WIN and s.connect_ex(("127.0.0.1", port)) == 0


class Brain:
    def __init__(self, eyes=False):
        self.eyes = eyes

    def __enter__(self):
        told = False
        while busy(8080):           # відкрите вікно «3-ЗАПУСК-МОЗКУ» тримає всю відеопам'ять
            if not told:
                say("Мозок уже відкритий в іншому вікні. Натисни там Enter, і я продовжу"); told = True
            time.sleep(3)
        path = os.environ.get("STUDIO_LLAMA") or os.path.join(AI, "llama", "llama-server.exe")
        brain = os.environ.get("STUDIO_BRAIN") or BRAIN
        if not os.path.exists(path) or not os.path.exists(brain):
            raise RuntimeError(f"не знайшов мозок: {brain if os.path.exists(path) else path}")
        with contextlib.closing(socket.socket()) as s:
            s.bind(("127.0.0.1", 0))
            self.port = s.getsockname()[1]
        gpu = []
        if WIN:
            with contextlib.suppress(OSError), open(os.path.join(AI, "setup", "brain-config.txt"), encoding="utf-8-sig") as f:
                gpu = f.readline().split()
            gpu += ["--lazy-mode", "on", "-ot", "per_layer_token_embd=CPU", "--cache-ram", "0"]
            if self.eyes and "--n-cpu-moe" in gpu:      # зорові треба ще близько гігабайта відеопам'яті
                gpu[gpu.index("--n-cpu-moe") + 1] = str(int(gpu[gpu.index("--n-cpu-moe") + 1]) + 6)
        cmd = [path, "-m", brain, "--host", "127.0.0.1", "--port", str(self.port), "-c", "8192", "-np", "1", "--jinja", "--reasoning", "off", *gpu]
        if self.eyes:
            cmd += ["--mmproj", os.environ.get("STUDIO_EYES") or model("eyes.gguf")]
        self.log = open(os.path.join(ROOT, "llama.log"), "w")
        self.p = subprocess.Popen(cmd, stdout=self.log, stderr=subprocess.STDOUT, cwd=os.path.dirname(path) or None)
        for _ in range(600):
            if self.p.poll() is not None:
                break
            with contextlib.suppress(OSError):
                if urllib.request.urlopen(f"http://127.0.0.1:{self.port}/health", timeout=3).status == 200:
                    return self
            time.sleep(1)
        self.__exit__()
        raise RuntimeError("мозок не стартував, деталі в llama.log")

    def __exit__(self, *a):
        p = getattr(self, "p", None)
        if p and p.poll() is None:
            p.terminate()
            with contextlib.suppress(subprocess.TimeoutExpired):
                p.wait(20)
            if p.poll() is None:
                p.kill()
        if getattr(self, "log", None):
            self.log.close()

    def ask(self, messages, schema=None, temperature=0.8, tokens=2500):
        body = {"messages": messages, "temperature": temperature, "max_tokens": tokens, "presence_penalty": 0.3, "top_p": 0.9, "top_k": 40, "chat_template_kwargs": {"enable_thinking": False}}
        if schema:
            body["response_format"] = {"type": "json_schema", "json_schema": {"name": "answer", "strict": True, "schema": schema}}
        req = urllib.request.Request(f"http://127.0.0.1:{self.port}/v1/chat/completions", json.dumps(body).encode(),
                                     {"Content-Type": "application/json"})
        with urllib.request.urlopen(req, timeout=1800) as r:
            text = json.load(r)["choices"][0]["message"]["content"]
        return json.loads(text) if schema else text


def obj(**props):
    return {"type": "object", "properties": props, "required": list(props), "additionalProperties": False}


TEXT = {"type": "string"}


# ---------- 1. сценарій ----------
def words(s):
    return len(re.findall(r"[\w’'-]+", s))


def faults(lines, n, lo, hi):
    total, out = sum(map(words, lines)), []
    if len(lines) != n: out.append(f"there must be exactly {n} lines, you wrote {len(lines)}")
    if not lo <= total <= hi: out.append(f"the whole story must be {lo}-{hi} words, yours is {total}: {'add detail' if total < lo else 'cut words'}")
    if lines and words(lines[0]) > 14: out.append("the first line must be at most 14 words")
    for i, x in enumerate(lines, 1):
        if words(x) > 20: out.append(f"line {i} is too long ({words(x)} words, max 20)")
        if re.search(r"[*#\[\]{}]|scene \d", x, re.I): out.append(f"line {i} must be only spoken words")
    return out


def write_shots(b, idea, lines):
    """Опис кожного малюнка. Звичайним текстом: у вкладеному JSON велика модель видавала сміття."""
    n, got = len(lines), {}
    for attempt in range(5):
        need = [i for i in range(n) if i not in got]
        if not need:
            break
        text = b.ask([{"role": "system", "content": "You are a storyboard artist. For every line describe what one still picture shows: who, doing what, where, camera angle. "
                       "15-35 words, present tense, only visible things, no writing or letters in the picture. If a line has two events, show the last one."},
                      {"role": "user", "content": f"The hero is {idea['hero']}\nPlace: {idea['place']}\nCall him 'the man'. Vary the framing: close-up, wide shot, over the shoulder, object detail. "
                       "If he sees himself on a screen, say that the screen shows the same man and how he looks there.\n\nWhole story:\n" + "\n".join(f"{i}. {x}" for i, x in enumerate(lines, 1))
                       + f"\n\nAnswer only with {len(need)} numbered lines, for lines {', '.join(str(i + 1) for i in need)}. Format:\nNUMBER. description"}], None, 0.6)
        for m in re.finditer(r"^\W*(\d+)\W+(.+)$", text, re.M):
            i, d = int(m[1]) - 1, m[2].strip(" *")
            if i in need and words(d) >= 8:
                got[i] = d
        say(f"  описи малюнків: {len(got)} з {n}")
    if len(got) < n:
        raise RuntimeError("модель не описала всі малюнки")
    hear = (("buzz", r"buzz"), ("knock", r"knock"), ("click", r"click(ed|s)? on"), ("rain", r"\brain"), ("tick", r"clock|3:15"))
    return [{"picture": got[i], "sound": next((k for k, r in hear if re.search(r, x, re.I)), "none")} for i, x in enumerate(lines)]


def write_script(ep, idea):
    path = os.path.join(ep, "script.json")
    n = idea.get("scenes", 12)
    lo, hi = idea.get("words", [140, 156])
    say("Сценарій: пише локальна модель")
    with Brain() as b:
        chat = [{"role": "system", "content": "You write one-minute narrated stories for short vertical videos. Plain spoken American English, "
                 "short sentences, concrete things the viewer can see, steady tension. Never explain the moral. Keep every fact consistent."},
                {"role": "user", "content": f"Story idea:\n{idea['idea']}\n\nNarrator: {idea['narrator']}\n\nWrite the narration as exactly {n} lines, "
                 f"{lo}-{hi} words in total (about {round((lo + hi) / 2 / n)} words per line). Each line is one picture on screen. "
                 f"Line 1 hooks at once. The last line is: \"{idea['last_line']}\" Follow the idea step by step, in the same order, and invent nothing that contradicts it."}]
        best = None
        for attempt in range(6):
            lines = [x.strip() for x in b.ask(chat, obj(lines={"type": "array", "items": TEXT, "minItems": n, "maxItems": n}), 0.8)["lines"]]
            bad = faults(lines, n, lo, hi)
            score = len(bad) * 100 + abs(sum(map(words, lines)) - (lo + hi) / 2)
            say(f"  спроба {attempt + 1}: {sum(map(words, lines))} слів, зауважень {len(bad)}")
            if best is None or score < best[0]:
                best = (score, lines)
            if not bad:
                break
            chat = chat[:2] + [{"role": "assistant", "content": json.dumps({"lines": lines})}, {"role": "user", "content": "Rewrite it. Fix: " + "; ".join(bad)}]
        lines = best[1]
        shots = write_shots(b, idea, lines)
        meta = b.ask([{"role": "user", "content": "Write a YouTube Shorts title (max 60 characters, no clickbait caps), a two-sentence description without spoilers, "
                       "and 4 hashtags for this story:\n" + "\n".join(lines)}],
                     obj(title=TEXT, description=TEXT, hashtags={"type": "array", "items": TEXT, "minItems": 4, "maxItems": 4}), 0.7)
    script = {**meta, "voice": idea.get("voice", "am_michael"), "hero": idea["hero"],
              "scenes": [{"text": t, "picture": s["picture"], "sound": s["sound"], "seed": 1000 + i} for i, (t, s) in enumerate(zip(lines, shots))]}
    save(path, script)
    return script


# ---------- 2. голос ----------
def make_voice(ep, script):
    import numpy as np
    from kokoro_onnx import Kokoro
    texts = [s["text"] for s in script["scenes"]]
    path, key = os.path.join(ep, "voice.npz"), digest("v2", texts, script["voice"])
    if os.path.exists(path):
        d = np.load(path)
        if str(d["key"]) == key:
            return [d[f"a{i}"] for i in range(len(texts))]
    say("Голос: озвучую")
    k = Kokoro(model("voice.onnx"), model("voices.bin"))
    speed, parts = 1.0, []
    for _ in range(3):          # швидкість підбираємо, щоб серія вийшла рівно на хвилину
        parts = []
        for t in texts:
            a, sr = k.create(t, voice=script["voice"], speed=speed, lang="en-us")
            a = np.asarray(a, dtype=np.float32).reshape(-1)
            loud = np.flatnonzero(np.abs(a) > 0.01)
            a = a[max(0, loud[0] - 500):loud[-1] + 1500] if len(loud) else a
            parts.append(np.interp(np.arange(0, len(a), sr / RATE), np.arange(len(a)), a).astype(np.float32))
        spoken, room = sum(len(a) for a in parts) / RATE, 58.5 - 1.2 - 0.25 * (len(parts) - 1)
        if TARGET[0] <= spoken + 58.5 - room <= TARGET[1]:
            break
        speed = min(1.2, max(0.85, speed * spoken / room))
    say(f"  {spoken:.1f} с мови, швидкість {speed:.2f}")
    np.savez(path, key=key, **{f"a{i}": a for i, a in enumerate(parts)})
    return parts


# ---------- 3. малюнки ----------
def make_pictures(ep, script, size):
    todo = []
    for i, s in enumerate(script["scenes"]):
        prompt = f"{script.get('style', STYLE)} The main character: {script['hero']} {s['picture']}"
        out, key = os.path.join(ep, "pictures", f"{i + 1:02d}.png"), digest("p1", prompt, s["seed"], size)
        if not os.path.exists(out) or load(out + ".json", {}).get("key") != key:
            todo.append((i, prompt, s["seed"], out, key))
    if not todo:
        return []
    os.makedirs(os.path.join(ep, "pictures"), exist_ok=True)
    say(f"Малюнки: {len(todo)} шт.")
    for i, prompt, seed, out, key in todo:
        t = time.time()
        while True:
            path = painter()
            cmd = [path, "--diffusion-model", model("painter.gguf"), "--llm", model("painter_text.gguf"), "--vae", model("painter_vae.safetensors"),
                   "-p", prompt, "--cfg-scale", "1.0", "--steps", "8", "-W", str(size[0]), "-H", str(size[1]), "-s", str(seed),
                   "--diffusion-fa", "--offload-to-cpu", "--vae-tiling", "-o", out]
            with open(os.path.join(ROOT, "painter.log"), "w") as log:
                r = subprocess.run(cmd, stdout=log, stderr=subprocess.STDOUT, cwd=os.path.dirname(path) or None)
            if r.returncode == 0 and picture_ok(out):
                choose(path)
                break
            if not other():
                raise RuntimeError(f"малюнок {i + 1} не вийшов (код {r.returncode}), деталі в painter.log")
        save(out + ".json", {"key": key})
        say(f"  {i + 1}/{len(script['scenes'])} за {time.time() - t:.0f} с")
    return [x[0] for x in todo]


def read_image(path):
    import cv2, numpy as np
    return cv2.imdecode(np.fromfile(path, np.uint8), cv2.IMREAD_COLOR)


def picture_ok(path):
    return os.path.exists(path) and read_image(path) is not None and float(read_image(path).std()) > 8


def look(ep, script, which):
    """Та сама модель дивиться на малюнки: чи це та сцена. Повертає номери невдалих."""
    import base64, cv2
    say("Перевіряю малюнки локальною моделлю")
    bad = []
    with Brain(eyes=True) as b:
        for i in which:
            s, im = script["scenes"][i], read_image(os.path.join(ep, "pictures", f"{i + 1:02d}.png"))
            im = cv2.resize(im, (448, int(448 * im.shape[0] / im.shape[1])), interpolation=cv2.INTER_AREA)
            url = "data:image/jpeg;base64," + base64.b64encode(cv2.imencode(".jpg", im)[1].tobytes()).decode()
            r = b.ask([{"role": "user", "content": [{"type": "image_url", "image_url": {"url": url}}, {"type": "text", "text":
                f"The picture should show: {s['picture']}\nFirst say what you really see. Then score 0-10 how well it matches, and list visible defects "
                "(extra limbs, broken face, letters or text). Empty string if none."}]}],
                      obj(seen=TEXT, score={"type": "integer", "minimum": 0, "maximum": 10}, defects=TEXT), 0.1, 400)
            s["check"] = r
            say(f"  {i + 1}: {r['score']}/10 {r['defects'][:80]}")
            if r["score"] < 5:
                bad.append(i)
    return bad


# ---------- 4. звук ----------
def effect(kind, seconds, rng):
    import numpy as np
    n = int(seconds * RATE); t = np.arange(n) / RATE; out = np.zeros(n, np.float32)
    def hit(at, length, wave):
        a = int(at * RATE); m = min(int(length * RATE), n - a)
        if m > 0: out[a:a + m] += wave(np.arange(m) / RATE)
    if kind == "buzz":
        for at in (0.1, 0.75):
            hit(at, 0.45, lambda x: 0.16 * np.sign(np.sin(2 * np.pi * 118 * x)) * np.minimum(1, np.minimum(x, 0.45 - x) * 60))
    elif kind == "tick":
        for at in np.arange(0, seconds, 0.5):
            hit(at, 0.03, lambda x: 0.22 * np.sin(2 * np.pi * 2400 * x) * np.exp(-x * 220))
    elif kind == "knock":
        for at in (0.2, 0.45, 0.7):
            hit(at, 0.2, lambda x: 0.6 * np.sin(2 * np.pi * 95 * x) * np.exp(-x * 32))
    elif kind == "heartbeat":
        for at in np.arange(0.1, seconds, 0.9):
            for d in (0, 0.2): hit(at + d, 0.2, lambda x: 0.55 * np.sin(2 * np.pi * 52 * x) * np.exp(-x * 20))
    elif kind == "click":
        hit(0.3, 0.05, lambda x: 0.5 * np.sin(2 * np.pi * 1500 * x) * np.exp(-x * 150))
    elif kind == "rain":
        z = rng.standard_normal(n).astype(np.float32)
        out = 0.05 * (z - np.convolve(z, np.ones(24) / 24, "same")) * np.minimum(1, np.minimum(t, seconds - t) * 3)
    return out.astype(np.float32)


def mix(script, parts):
    """Голос, тихий низький фон і звуки сцен. Усе синтезоване тут, тож чужих прав немає."""
    import numpy as np
    rng, gap, starts, at = np.random.default_rng(7), 0.25, [], 0.2
    for a in parts:
        starts.append(at); at += len(a) / RATE + gap
    total = at - gap + 1.0
    n = int(total * RATE); t = np.arange(n) / RATE; voice = np.zeros(n, np.float32); bed = np.zeros(n, np.float32)
    for f, v in ((55, 0.05), (82.4, 0.03), (110.3, 0.018), (164.6, 0.008)):
        bed += (v * np.sin(2 * np.pi * f * t) * (0.7 + 0.3 * np.sin(2 * np.pi * t / (7 + f / 40)))).astype(np.float32)
    bed *= np.minimum(1, np.minimum(t / 2, (total - t) / 1.5)).astype(np.float32)
    ends = starts[1:] + [total]
    for a, s, e, sc in zip(parts, starts, ends, script["scenes"]):
        i = int(s * RATE); voice[i:i + len(a)] += a[:n - i]
        fx = effect(sc.get("sound", "none"), e - s, rng); bed[i:i + len(fx)] += fx[:n - i] * 0.6
        m = int(0.18 * RATE); j = max(0, i - m)                                # легкий подих на зміні кадру
        bed[j:j + m] += (0.03 * rng.standard_normal(m) * np.linspace(0, 1, m) ** 2).astype(np.float32)[:n - j]
    return voice + bed, [0.0] + starts[1:] + [total], starts


# ---------- 5. монтаж ----------
def captions(script, parts, starts):
    out = []
    for s, a, at in zip(script["scenes"], parts, starts):
        w = s["text"].split(); groups, cur = [], []
        for x in w:
            cur.append(x)
            if len(cur) == 3 or x[-1] in ".,!?;:—" or len(" ".join(cur)) > 15:
                groups.append(" ".join(cur)); cur = []
        if cur: groups.append(" ".join(cur))
        weight = [len(re.sub(r"\W", "", g)) + 2 + 3 * (g[-1] in ".!?,") for g in groups]; dur, t = len(a) / RATE, at
        for g, k in zip(groups, weight):
            d = dur * k / sum(weight); out.append((t, t + d, g.strip(".,;:—\"“”"))); t += d
    return out


def caption_image(text, cache={}):
    import numpy as np
    from PIL import Image, ImageDraw, ImageFont
    if text not in cache:
        size = 104
        while True:
            font = ImageFont.truetype(os.path.join(ROOT, "LilitaOne-Regular.ttf"), size)
            x0, y0, x1, y1 = font.getbbox(text, stroke_width=10)
            if x1 - x0 <= W - 120 or size < 50: break
            size -= 6
        im = Image.new("RGBA", (x1 - x0 + 8, y1 - y0 + 8), (0, 0, 0, 0))
        ImageDraw.Draw(im).text((4 - x0, 4 - y0), text, font=font, fill=(255, 255, 255), stroke_width=10, stroke_fill=(15, 15, 20))
        cache[text] = np.asarray(im).astype(np.float32)
    return cache[text]


def loudness(source, chain=""):
    import imageio_ffmpeg
    err = subprocess.run([imageio_ffmpeg.get_ffmpeg_exe(), *source, "-vn", "-af", chain + "ebur128", "-f", "null", "-"], capture_output=True).stderr.decode("utf-8", "replace")
    found = re.findall(r"I:\s+(-?[\d.]+) LUFS", err)
    return float(found[-1]) if found else None


def level(raw):
    """Рівна гучність −14 LUFS: стискаємо, міряємо, додаємо рівно стільки, скільки бракує, піки тримає обмежувач."""
    source, gain = ["-f", "f32le", "-ar", str(RATE), "-ac", "1", "-i", raw], 0.0
    chain = lambda g: f"acompressor=threshold=-22dB:ratio=3:attack=5:release=90,volume={g:.2f}dB,alimiter=limit=0.82:level=false"
    for _ in range(4):
        now = loudness(source, chain(gain) + ",")
        if now is None or abs(now + 14) < 0.3: break
        gain += -14 - now
    return chain(gain)


def render(ep, script, parts):
    import cv2, imageio_ffmpeg, numpy as np
    say("Монтаж")
    audio, cuts, starts = mix(script, parts)
    raw = os.path.join(ep, "audio.f32"); audio.astype("<f4").tofile(raw)
    subs, out = captions(script, parts, starts), os.path.join(ep, "video.mp4")
    images = [read_image(os.path.join(ep, "pictures", f"{i + 1:02d}.png")) for i in range(len(parts))]
    moves = [(1.02, 1.16, 0, 0), (1.16, 1.03, 0, 0), (1.13, 1.13, -1, 0), (1.04, 1.18, 0, -0.6), (1.13, 1.13, 1, 0), (1.18, 1.05, 0, 0.5)]
    def frame(i, t):
        im = images[i]; h, w = im.shape[:2]; a, b, dx, dy = moves[i % len(moves)]
        p = min(1, max(0, (t - cuts[i]) / max(0.1, cuts[i + 1] - cuts[i]))); z = max(W / w, H / h) * (a + (b - a) * p); q = 2 * p - 1
        sx, sy = (w * z - W) / 2, (h * z - H) / 2
        m = np.float32([[z, 0, -sx - dx * q * sx * 0.9], [0, z, -sy - dy * q * sy * 0.9]])
        return cv2.warpAffine(im, m, (W, H), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)
    cmd = [imageio_ffmpeg.get_ffmpeg_exe(), "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "bgr24", "-s", f"{W}x{H}", "-r", str(FPS), "-i", "-",
           "-f", "f32le", "-ar", str(RATE), "-ac", "1", "-i", raw, "-af", level(raw), "-ar", str(RATE), "-c:a", "aac", "-b:a", "192k",
           "-c:v", "libx264", "-preset", "medium", "-crf", "19", "-pix_fmt", "yuv420p", "-movflags", "+faststart", "-shortest", out + ".tmp.mp4"]
    p = subprocess.Popen(cmd, stdin=subprocess.PIPE)
    i, fade = 0, 0.2
    for f in range(int(cuts[-1] * FPS)):
        t = f / FPS
        while i + 1 < len(images) and t >= cuts[i + 1]: i += 1
        im = frame(i, t)
        if i and t - cuts[i] < fade:
            im = cv2.addWeighted(frame(i - 1, t), 1 - (t - cuts[i]) / fade, im, (t - cuts[i]) / fade, 0)
        for a, b, text in subs:
            if a <= t < b:
                c = caption_image(text); k = min(1, 0.86 + (t - a) * 1.6)
                if k < 1: c = cv2.resize(c, None, fx=k, fy=k, interpolation=cv2.INTER_AREA)
                h, w = c.shape[:2]; x, y = (W - w) // 2, int(H * 0.69) - h // 2
                alpha = c[:, :, 3:] / 255; im[y:y + h, x:x + w] = im[y:y + h, x:x + w] * (1 - alpha) + c[:, :, 2::-1] * alpha
        p.stdin.write(im.tobytes())
    p.stdin.close()
    if p.wait():
        raise RuntimeError("ffmpeg не склав відео")
    os.remove(raw); os.replace(out + ".tmp.mp4", out)
    return out


# ---------- 6. перевірка готового ----------
def verify(ep, script, out):
    import cv2, numpy as np
    v = cv2.VideoCapture(out); n = int(v.get(cv2.CAP_PROP_FRAME_COUNT)); size = (int(v.get(3)), int(v.get(4))); seconds = n / v.get(cv2.CAP_PROP_FPS)
    thumbs = []
    for k in range(12):
        v.set(cv2.CAP_PROP_POS_FRAMES, int((k + 0.5) * n / 12)); ok, im = v.read()
        if ok: thumbs.append(cv2.resize(im, (270, 480)))
    loud = loudness(["-i", out])
    sheet = np.vstack([np.hstack(thumbs[:6]), np.hstack(thumbs[6:12])]); cv2.imencode(".jpg", sheet)[1].tofile(os.path.join(ep, "sheet.jpg"))
    checks = {"тривалість 55–61 с": 55 <= seconds <= 61, "1080×1920": size == (W, H), "гучність −16…−12 LUFS": loud is not None and -16 <= loud <= -12,
              "немає чорних кадрів": len(thumbs) == 12 and min(float(x.std()) for x in thumbs) > 8,
              "малюнки відповідають сценам": all(s.get("check", {}).get("score", 10) >= 5 for s in script["scenes"])}
    report = {"seconds": round(seconds, 1), "loudness": loud, "checks": checks, "ok": all(checks.values()), "made": time.strftime("%Y-%m-%d %H:%M")}
    save(os.path.join(ep, "report.json"), report)
    for k, ok in checks.items(): say(f"  {'✅' if ok else '❌'} {k}")
    return report


def make(ep, size, eyes=True):
    began, idea = time.time(), load(os.path.join(ep, "idea.json"))
    script = load(os.path.join(ep, "script.json")) or write_script(ep, idea)
    if any(words(s["picture"]) < 8 for s in script["scenes"]):
        say("Описую малюнки"); script["hero"] = idea["hero"]
        with Brain() as b:
            for s, shot in zip(script["scenes"], write_shots(b, idea, [s["text"] for s in script["scenes"]])): s.update(shot)
        save(os.path.join(ep, "script.json"), script)
    parts = make_voice(ep, script)
    which = make_pictures(ep, script, size)
    for round_ in range(3):
        if not which or not eyes: break
        bad = look(ep, script, which)
        if not bad or round_ == 2: break
        for i in bad: script["scenes"][i]["seed"] += 77
        which = make_pictures(ep, script, size)
    save(os.path.join(ep, "script.json"), script)
    out = render(ep, script, parts); report = verify(ep, script, out)
    say(f"{'🎬 Готово' if report['ok'] else '⚠️ Зроблено, але є зауваження'}: {out} · {report['seconds']} с · робив {(time.time() - began) / 60:.0f} хв")


def stamp(ep):
    return [os.path.getmtime(os.path.join(ep, f)) for f in ("idea.json", "script.json") if os.path.exists(os.path.join(ep, f))]


def main():
    p = argparse.ArgumentParser(); p.add_argument("--once", action="store_true"); p.add_argument("--size", default="768x1344"); p.add_argument("--no-eyes", action="store_true")
    a = p.parse_args(); size = [int(x) for x in a.size.split("x")]
    free = shutil.disk_usage(ROOT).free / 2**30
    if free < 25 and not os.path.exists(os.path.join(ROOT, "models", "painter.gguf")):
        raise SystemExit(f"На диску вільно {free:.0f} ГБ, а треба хоча б 25")
    seen, waiting, code = {}, False, os.path.getmtime(__file__)
    while True:
        if os.path.getmtime(__file__) != code:
            say("Студію оновлено, перезапускаюсь"); time.sleep(2)
            raise SystemExit(subprocess.run([sys.executable, *sys.argv]).returncode)
        base = os.path.join(ROOT, "episodes")
        for name in sorted(os.listdir(base)):
            ep = os.path.join(base, name)
            if not os.path.exists(os.path.join(ep, "idea.json")) or seen.get(ep) == stamp(ep): continue
            waiting = False; say(f"=== {name}")
            try: make(ep, size, not a.no_eyes)
            except Exception as e:
                say(f"❌ {name}: {e}")
                with open(os.path.join(ROOT, "studio.log"), "a", encoding="utf-8") as f: f.write(traceback.format_exc())
            seen[ep] = stamp(ep)
        if a.once: return
        if not waiting: say("Чекаю нових серій або правок. Вікно можна закрити, коли не треба."); waiting = True
        time.sleep(5)


if __name__ == "__main__":
    with contextlib.suppress(Exception): sys.stdout.reconfigure(encoding="utf-8")
    try: main()
    except KeyboardInterrupt: pass
