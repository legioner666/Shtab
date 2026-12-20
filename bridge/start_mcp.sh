#!/data/data/com.termux/files/usr/bin/bash
# Pocket AGI MCP: server + tunnel, both restart themselves if they crash.
# Тунель: якщо є ~/.pocket_mcp_domain (постійна адреса ngrok) — ngrok, інакше тимчасовий cloudflared.
termux-wake-lock
cd ~
mkdir -p ~/mcp_logs

( while true; do
    python ~/pocket_mcp.py >> ~/mcp_logs/server.log 2>&1
    echo "$(date) server stopped, restart in 5s" >> ~/mcp_logs/server.log; sleep 5
  done ) &

if [ -s ~/.pocket_mcp_domain ]; then
  DOMAIN=$(tr -d ' \n' < ~/.pocket_mcp_domain); DOMAIN=${DOMAIN#https://}; DOMAIN=${DOMAIN%/}
  # Go-програмам у Termux потрібен /etc/resolv.conf — даємо його через proot
  ( while true; do
      proot -b "$PREFIX/etc/resolv.conf:/etc/resolv.conf" ~/bin/ngrok http 8765 --url "https://$DOMAIN" \
        --log stdout --log-format logfmt >> ~/mcp_logs/tunnel.log 2>&1
      echo "$(date) ngrok stopped, restart in 10s" >> ~/mcp_logs/tunnel.log; sleep 10
    done ) &
  sleep 8
  echo "Постійна адреса конектора: https://$DOMAIN/mcp"
else
  ( while true; do
      cloudflared tunnel --no-autoupdate --url http://127.0.0.1:8765 >> ~/mcp_logs/tunnel.log 2>&1
      echo "$(date) tunnel stopped, restart in 10s" >> ~/mcp_logs/tunnel.log; sleep 10
    done ) &
  sleep 15
  echo "Тимчасова адреса (змінюється після перезапуску):"
  grep -o 'https://[a-z0-9-]*\.trycloudflare\.com' ~/mcp_logs/tunnel.log | tail -1
fi
echo "Адреса для claude.ai: python ~/pocket_mcp.py connector"
wait
