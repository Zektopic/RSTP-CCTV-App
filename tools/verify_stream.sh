#!/usr/bin/env bash
# End-to-end hardware verification for a running RTSP CCTV App device.
# Run from a PC with curl, ffprobe, and ffmpeg installed.
#
#   tools/verify_stream.sh <device-ip> [user:password]   # over Wi-Fi: HTTP + RTSP TCP & UDP
#   tools/verify_stream.sh --adb [user:password]         # over USB: adb forward, TCP only
#
# Environment overrides:
#   RTSP_PORT (default: 8554), HTTP_PORT (default: 8080),
#   RTSP_PATH (default: stream), DURATION (default: 10 seconds).
set -uo pipefail

RTSP_PORT="${RTSP_PORT:-8554}"
HTTP_PORT="${HTTP_PORT:-8080}"
RTSP_PATH="${RTSP_PATH:-stream}"
DURATION="${DURATION:-10}"

if [[ $# -lt 1 ]]; then
    sed -n '2,10p' "$0"
    exit 2
fi

for cmd in curl ffprobe ffmpeg; do
    if ! command -v "$cmd" >/dev/null 2>&1; then
        echo "Missing required tool: $cmd" >&2
        exit 2
    fi
done

udp=1
if [[ "$1" == "--adb" ]]; then
    if ! command -v adb >/dev/null 2>&1; then
        echo "Missing required tool: adb" >&2
        exit 2
    fi
    adb forward "tcp:$RTSP_PORT" "tcp:$RTSP_PORT" >/dev/null &&
        adb forward "tcp:$HTTP_PORT" "tcp:$HTTP_PORT" >/dev/null || {
        echo "adb forward failed" >&2
        exit 2
    }
    host="127.0.0.1"
    udp=0  # adb forwards TCP only
else
    host="$1"
fi
creds="${2:-}"

curl_auth=()
rtsp_userinfo=""
if [[ -n "$creds" ]]; then
    curl_auth=(-u "$creds")
    rtsp_userinfo="${creds}@"
fi

http="http://$host:$HTTP_PORT"
rtsp="rtsp://${rtsp_userinfo}$host:$RTSP_PORT/${RTSP_PATH#/}"

passed=0
failed=0
ok()  { echo "  PASS  $*"; passed=$((passed + 1)); }
bad() { echo "  FAIL  $*"; failed=$((failed + 1)); }

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

echo "== HTTP ($http)"
status="$(curl -fsS --max-time 5 "${curl_auth[@]}" "$http/status" 2>/dev/null || true)"
if [[ -z "$status" ]]; then
    bad "GET /status -- no answer from $http (server stopped, wrong IP, or wrong credentials)"
    echo
    echo "$passed passed, $failed failed"
    exit 1
fi

if grep -Eq '"streaming"[[:space:]]*:[[:space:]]*true' <<< "$status"; then
    ok "GET /status reports streaming=true"
else
    bad "GET /status reports streaming=false"
fi

active_codec="$(sed -n 's/.*"activeCodec"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' <<< "$status" | head -n1)"
resolution="$(sed -n 's/.*"resolution"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' <<< "$status" | head -n1)"
rotation="$(sed -n 's/.*"cameraRotation"[[:space:]]*:[[:space:]]*\([0-9]*\).*/\1/p' <<< "$status" | head -n1)"
echo "        activeCodec=${active_codec:-?} resolution=${resolution:-?} rotation=${rotation:-?}deg"

if [[ -n "$creds" ]]; then
    code="$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 "$http/status")"
    if [[ "$code" == "401" ]]; then
        ok "unauthenticated GET /status refused (401)"
    else
        bad "unauthenticated GET /status returned $code (expected 401)"
    fi
fi

code="$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 "${curl_auth[@]}" \
    -X POST -H "Origin: http://evil.example" "$http/action/set-setting")"
if [[ "$code" == "403" ]]; then
    ok "cross-origin POST refused (403)"
else
    bad "cross-origin POST returned $code (expected 403)"
fi

code="$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 "${curl_auth[@]}" \
    -H "Sec-Fetch-Site: cross-site" "$http/action/toggle-stream")"
if [[ "$code" == "403" ]]; then
    ok "cross-site Sec-Fetch-Site action refused (403)"
else
    bad "cross-site Sec-Fetch-Site action returned $code (expected 403)"
fi

if curl -fsS --max-time 6 "${curl_auth[@]}" -o "$tmp/shot.jpg" "$http/shot.jpg"; then
    magic="$(od -An -tx1 -N2 "$tmp/shot.jpg" | tr -d ' \n')"
    if [[ "$magic" == "ffd8" ]]; then
        ok "GET /shot.jpg ($(wc -c < "$tmp/shot.jpg") bytes, valid JPEG)"
    else
        bad "GET /shot.jpg did not start with JPEG SOI marker (got $magic)"
    fi
else
    bad "GET /shot.jpg failed"
fi

echo "== RTSP (rtsp://$host:$RTSP_PORT/${RTSP_PATH#/})"
probe="$(timeout 20 ffprobe -v error -timeout 5000000 -rtsp_transport tcp \
    -show_entries stream=codec_name,width,height,avg_frame_rate \
    -of default=nw=1 "$rtsp" 2>&1 || true)"
if grep -q "codec_name=" <<< "$probe"; then
    ok "DESCRIBE/SDP: $(tr '\n' ' ' <<< "$probe")"
else
    bad "ffprobe failed: ${probe:-no output}"
fi

decode_rtsp() {
    local transport="$1"
    local log="$tmp/decode_${transport}.log"
    local progress="$tmp/progress_${transport}.txt"
    timeout $((DURATION + 20)) ffmpeg -hide_banner -nostats -loglevel error \
        -timeout 5000000 -progress "$progress" \
        -rtsp_transport "$transport" -t "$DURATION" -i "$rtsp" -f null - >"$log" 2>&1 || true
    local frames
    frames="$(grep '^frame=' "$progress" 2>/dev/null | tail -n1 | cut -d= -f2)"
    frames="${frames:-0}"
    local errors
    errors="$(grep -ci 'error\|corrupt\|non-existing' "$log" || true)"
    if (( frames >= DURATION * 5 )); then
        ok "RTSP/$transport: decoded $frames frames in ${DURATION}s ($errors decoder complaints)"
    else
        bad "RTSP/$transport: decoded only $frames frames in ${DURATION}s"
        head -n 5 "$log" | sed 's/^/        /'
    fi
}

decode_rtsp tcp
if [[ "$udp" -eq 1 ]]; then
    decode_rtsp udp
else
    echo "  SKIP  RTSP/udp (adb forward is TCP-only; pass device IP to test UDP)"
fi

echo
echo "$passed passed, $failed failed"
[[ "$failed" -eq 0 ]]
