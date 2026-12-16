#!/bin/sh
# Writes Galène's two config files from the environment, then starts it behind nginx.
set -eu

fail() { echo "galene: $1" >&2; exit 1; }

: "${GALENE_KEY:?galene: set GALENE_KEY in the Spring .env file}"
: "${GALENE_URL:?galene: set GALENE_URL in the Spring .env file}"
: "${GALENE_TURN:?galene: set GALENE_TURN in the Spring .env file, as <public IP>:1194}"
GALENE_ALLOW_ORIGIN="${GALENE_ALLOW_ORIGIN:-https://pages.opencodingsociety.com}"

# These go into JSON, so refuse anything that isn't plainly a key or an address.
case "$GALENE_KEY" in *[!A-Za-z0-9_-]*) fail "GALENE_KEY must be base64url (docs/calls-deployment.md, step 2)" ;; esac
[ "${#GALENE_KEY}" -ge 43 ] || fail "GALENE_KEY is too short: it must be 32 random bytes in base64url"
for url in "$GALENE_URL" "$GALENE_ALLOW_ORIGIN"; do
    case "$url" in *[!A-Za-z0-9:/._-]*) fail "not a plain URL: $url" ;; esac
done

dir="${GALENE_DIR:-/galene}"
umask 077
mkdir -p "$dir/data" "$dir/groups"

cat > "$dir/data/config.json" <<EOF
{"allowOrigin": ["$GALENE_ALLOW_ORIGIN"], "proxyURL": "${GALENE_URL%/}/"}
EOF

cat > "$dir/groups/ocs.json" <<EOF
{"auto-subgroups": true, "autokick": true, "authKeys": [{"kty": "oct", "alg": "HS256", "k": "$GALENE_KEY"}]}
EOF

cd "$dir"
exec ./galene -insecure -http 127.0.0.1:8443 -turn "$GALENE_TURN" -udp-range 40000-49999
