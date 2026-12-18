#!/data/data/com.termux/files/usr/bin/bash
# Pocket AGI MCP: server + tunnel, both restart themselves if they crash.
termux-wake-lock
cd ~
mkdir -p ~/mcp_logs

( while true; do
    python ~/pocket_mcp.py >> ~/mcp_logs/server.log 2>&1
    echo "$(date) server stopped, restart in 5s" >> ~/mcp_logs/server.log; sleep 5
  done ) &

( while true; do
    cloudflared tunnel --no-autoupdate --url http://127.0.0.1:8765 >> ~/mcp_logs/tunnel.log 2>&1
    echo "$(date) tunnel stopped, restart in 10s" >> ~/mcp_logs/tunnel.log; sleep 10
  done ) &

sleep 15
echo "Tunnel address:"
grep -o 'https://[a-z0-9-]*\.trycloudflare\.com' ~/mcp_logs/tunnel.log | tail -1
echo "Add /<token>/mcp — tokens: python ~/pocket_mcp.py agents"
wait
