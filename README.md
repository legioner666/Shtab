# Штаб

Android-додаток для спілкування і делегування задач між власником, Pocket AGI, Claude, GPT та іншими ШІ.

Де зараз проєкт і що далі — у [PROJECT_STATUS.md](PROJECT_STATUS.md). Як працювати ШІ — у [docs/FOR_AI.md](docs/FOR_AI.md).

- **Команда**: хто чим зайнятий, «Доручити», «Написати», нові результати, пауза Pocket AGI, тема для обговорення (`daemon/team.py`).
- **Задачі** живуть у Notion («Завдання ШІ»). Кожна має журнал: записи лише додаються. Claude й GPT запускаються одним дотиком.
- **Від мене**: усе, що чекає рішення власника: питання ШІ, плани Pocket AGI, дозволи на захищені дії, задачі «Потрібен власник».
- **Розмова**: робочий чат у Notion, дошка й особисті чати — лише на телефоні (`daemon/messenger.py`, SQLite).
- **Відео**: колишній застосунок «Кадр» (серії, журнал, завдання).
- **Pocket AGI**: чи все працює, плани, вебпанель з історією.
- **Файли**: папка Download/AI з підпапками.
- **Доступи**: які ШІ бачать телефон через міст, які папки, екран, журнал їхніх дій.
- **Збій додатка** не зникає: «Команда» покаже його й одним дотиком складе задачу для Claude (лише місце в коді, без текстів).
- **Сповіщення** приходять одразу: міст або демон каже додатку «є нове» через `am broadcast`, без вмісту. Запасна перевірка — раз на 15 хвилин.
- Мережа: лише 127.0.0.1 (див. `network_security_config.xml`). Дозволи: INTERNET, сповіщення й ті, що додає WorkManager для фонової перевірки. Ключ Notion лишається в Termux.

## Міст (`bridge/`)

MCP-сервер для Termux без залежностей. Порт 8765 — для ШІ (через тунель), порт 8766 — лише для додатка.
Кожен ШІ має свій ключ, свої папки й перемикачі; секрети (`~/.secrets`, ключі, токени) і файли самого моста заблоковані завжди;
нічого не видаляється назавжди (`_trash`, кожна версія файлу — у `.bak`); кожна дія пишеться в `~/pocket_mcp_log.md`.
Екран телефона (необов'язково, через Shizuku, кожна дія з дозволу власника): `python ~/pocket_mcp.py phone-setup`.

```
cp bridge/pocket_mcp.py bridge/start_mcp.sh ~/ && chmod +x ~/start_mcp.sh
pkg install python cloudflared
~/start_mcp.sh                    # міст + тунель, обидва перезапускаються самі
python ~/pocket_mcp.py pair       # код для вкладки «Доступи»
```

## Хаб (`hub/agi_hub.py`)

Локальний API на 127.0.0.1:8091 у Termux (`~/pocket-agi/daemon/agi_hub.py`): задачі й розмова з кешем, плани Pocket AGI,
папки, стан системи. Підписані запити (HMAC), `Idempotency-Key` для задач. Тести: `cd hub && python3 -m unittest discover -s tests`.

## Збірка

`gradle testDebugUnitTest assembleDebug` (JDK 17+, Android SDK 35). CI: `.github/workflows/build.yml`; знімки екранів — в артефакті `screens`.
Ключ `keystore/shtab-debug.keystore` — стандартний debug-ключ (пароль android), щоб збірки
оновлювали одна одну. Для Google Play потрібен окремий release-ключ, не в репозиторії.

## Встановлення частини для Termux

```
curl -fsSL https://raw.githubusercontent.com/legioner666/Shtab/<коміт>/tools/shtab_termux.py -o ~/shtab_termux.py && python ~/shtab_termux.py <коміт>
```

Скрипт звіряє версії на телефоні, проганяє тести, робить копію в `~/pocket-agi/backups/shtab/`, ставить `daemon/`, `hub/`, `bridge/`,
перезапускає й перевіряє. Не запустилось — сам повертає старе. Файл, який змінив хтось інший, не чіпає; свої версії пам'ятає.
Відкат на одне встановлення: `python ~/shtab_termux.py --undo`. Тести: `cd tools && python3 -m unittest discover -s tests`.
