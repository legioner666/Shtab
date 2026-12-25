#!/data/data/com.termux/files/usr/bin/bash
# Міст 6.6.0: екран телефона через Shizuku. Запуск: bash install_screen.sh
OLD=9f8ab9150c993683cfbf6a7d6c0aa75d0a434ec39a11d4b8b091021cfcd181f5
NEW=c24fc63a69e0b28868595b621c16f0b042d57c991cc4c82a0ca75f44f858d447
AI=${AI:-/storage/emulated/0/Download/AI}
SRC=$AI/claude/pocket_mcp_6.6.0.py
CUR=$HOME/pocket_mcp.py
D=$HOME/.pocket_phone
stop() { echo; echo "❌ $1"; exit 1; }
sum() { sha256sum "$1" 2>/dev/null | cut -d' ' -f1; }

[ "$(sum "$SRC")" = "$NEW" ] || stop "Файл моста пошкоджений або відсутній. Напиши про це Claude."
have=$(sum "$CUR")
[ "$have" = "$OLD" ] || [ "$have" = "$NEW" ] || stop "Міст на телефоні відрізняється від версії 6.5.0 з GitHub. Нічого не змінено, напиши Claude."
[ -f "$AI/rish" ] && [ -f "$AI/rish_shizuku.dex" ] || stop "Немає файлів rish у Download/AI. У Shizuku: «Використання в терміналі» → експортуй їх туди."

echo "1/4 Готую доступ через Shizuku. Якщо з'явиться вікно Shizuku, натисни «Дозволити»."
mkdir -p "$D" && chmod 700 "$D"
rm -f "$D/rish" "$D/rish_shizuku.dex"
cp "$AI/rish" "$AI/rish_shizuku.dex" "$D/" && chmod 500 "$D/rish" && chmod 400 "$D/rish_shizuku.dex" || stop "Не вдалося скопіювати rish."
python "$SRC" phone-check || stop "Shizuku не відповів. Відкрий Shizuku, запусти службу і повтори команду. Міст не змінено."

echo "2/4 Ставлю міст 6.6.0"
[ "$have" = "$NEW" ] || cp "$CUR" "$CUR.6.5.0.bak" || stop "Не вдалося зберегти стару версію."
cp "$SRC" "$CUR.new" && mv "$CUR.new" "$CUR" || stop "Не вдалося записати міст."

echo "3/4 Вмикаю екран для Claude"
python "$CUR" phone claude on || stop "Не вдалося ввімкнути екран."

echo "4/4 Перезапускаю міст"
pkill -f 'pocket_mcp\.py$'
sleep 9
python - <<'PY' || { [ -f "$CUR.6.5.0.bak" ] && cp "$CUR.6.5.0.bak" "$CUR"; pkill -f 'pocket_mcp\.py$'; stop "Новий міст не запустився, повернув 6.5.0. Якщо Claude не бачить телефон: bash ~/start_mcp.sh"; }
import socket, sys, time
for _ in range(20):
    try:
        socket.create_connection(("127.0.0.1", 8765), 1).close(); sys.exit(0)
    except OSError:
        time.sleep(1)
sys.exit(1)
PY
echo
echo "✅ Готово. Напиши Claude: «встановив»"
echo "Вимкнути екран будь-коли: python ~/pocket_mcp.py phone claude off"
