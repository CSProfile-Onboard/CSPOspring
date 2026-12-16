# Calls Deployment Guide

By default calls need no setup: `calls.media=mesh` has the browsers send video straight to each
other, with Spring passing their connection messages over the chat socket (`/ws-chat`, which must
already be reachable for Messages). The only thing worth adding is a TURN server for networks that
block direct connections between browsers (some school networks): put its `turn:` url in
`CALLS_ICE_URLS` (comma-separated, after the STUN urls) with `CALLS_TURN_USERNAME` and
`CALLS_TURN_CREDENTIAL`. Galène's own relay (below) can serve as one. `CALLS_ENABLED=false` turns
calls off.

The rest of this guide is for `calls.media=galene` (`CALLS_MEDIA=galene`), for calls bigger than
`calls.mesh.max-people` or a room display. Those video calls need a [Galène](https://galene.org)
server next to Spring. Galène (MIT) forwards each
person's video to the others; Spring never carries media. Spring signs a short pass for each person
and keeps a connection of its own to each call, so Galène needs no accounts and calls nothing back.
This guide sets one up and turns calls on. How the calls code works is in
[calls-architecture.md](calls-architecture.md).

## Production with Docker

This does steps 1 to 3 below for you, on Spring's server or a server of its own. Do it in this order.

1. **DNS:** point `galene.opencodingsociety.com` at the server.
2. **Firewall** (AWS security group): open 80/TCP, 443/TCP, 1194/TCP and UDP, and 40000-49999/UDP.
3. **`.env`** in the Spring directory. Make the key with the command in step 2 below. `GALENE_TURN` is
   the server's public IP, which a cloud server behind NAT can't find for itself:

   ```text
   GALENE_URL=https://galene.opencodingsociety.com
   GALENE_KEY=<the key>
   GALENE_TURN=<public IP>:1194
   CALLS_MEDIA=galene
   ```

4. **Start Galène.** It stops with a message if a value is missing or malformed:

   ```bash
   docker compose --env-file .env -f galene/docker-compose.yml up -d --build
   ```

5. **HTTPS:** copy `nginx_galene.conf` into nginx's sites, then:

   ```bash
   sudo certbot --nginx -d galene.opencodingsociety.com
   ```

6. **Rebuild Spring** so it reads `.env`. A plain `docker compose restart` doesn't:

   ```bash
   docker compose up -d --build
   ```

7. **Check:** signed in on the Pages site, `GET /api/calls/live` answers `[]`, not
   `404 {"reason":"calls_disabled"}`.
8. **Turn on the page:** set `enabled: true` under `calls:` in the Pages `_config.yml`, then try a
   call (step 5 below).

A server of its own needs only this repo's `galene` directory, `nginx_galene.conf` and a `.env` with
the first three lines; steps 6 to 8 still happen on Spring and Pages.

## 1. Build Galène

Galène is one Go program. Build it at the release tag (Go 1.24 or later):

```bash
git clone --branch galene-1.2.2 --depth 1 https://github.com/jech/galene.git
cd galene
CGO_ENABLED=0 go build -ldflags='-s -w'
```

For a server of another kind, set `GOOS` and `GOARCH`, for example
`CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -ldflags='-s -w'` for an ARM server.

## 2. Make the key

Spring signs passes with an HS256 key that Galène also holds. Make one, 32 random bytes in base64url:

```bash
openssl rand -base64 32 | tr '+/' '-_' | tr -d '='
```

Keep it secret: anyone with it can sign a pass into any call. It goes in two places below and
nowhere else.

## 3. Set up the server

On a small server of its own (a `c7g.large` on AWS fits a club or class pilot), with a DNS name such
as `galene.opencodingsociety.com` pointing at it, copy the `galene` binary and the `static`
directory, and make `data` and `groups` next to them.

`data/config.json` lets the Pages site's browsers in:

```json
{
    "allowOrigin": ["https://pages.opencodingsociety.com"]
}
```

`groups/ocs.json` is the one group every call lives under. Each call is the subgroup
`ocs/<room>`, made when the first person joins and gone when the last leaves, so Spring never
creates groups. It has no users, so nobody can join without a pass from Spring. `autokick` sends
everyone out of a call that Spring, its only operator, isn't in, so nobody stays in a call the
safety rules can't see. A Spring restart drops the calls in progress, and their pages offer Rejoin:

```json
{
    "auto-subgroups": true,
    "autokick": true,
    "authKeys": [
        {"kty": "oct", "alg": "HS256", "k": "<the key from step 2>"}
    ]
}
```

Galène serves HTTPS itself. Put the TLS certificate in `data/cert.pem` and its key in
`data/key.pem` (for example from Let's Encrypt, renewed monthly). Run it as its own user, with
systemd or similar, from the directory that holds those files. Port 443 gets through school
networks best; a user other than root needs permission to use it (in systemd,
`AmbientCapabilities=CAP_NET_BIND_SERVICE`):

```bash
ulimit -n 65536
./galene -http :443
```

Ports to open: 443/TCP (the page and the WebSocket), 1194/TCP and UDP (Galène's built-in relay,
which gets video through school networks), and UDP for media. Galène picks the media ports itself;
`-udp-range 40000-49999` keeps them to one range for the firewall. Galène assumes the server has a
public address; behind NAT it needs a separate relay (`galene-install.md` in its repository).

## 4. Give Spring the server and the key

In Spring's `.env`:

```text
GALENE_URL=https://galene.opencodingsociety.com
GALENE_KEY=<the key from step 2>
calls.enabled=true
```

`GALENE_URL` is where browsers reach Galène, with its port if it isn't 443. Restart Spring. On boot
it creates the `call_room` and `call_attendance` tables.

## 5. Try one call

Open a call from a group on the Pages site in two browsers: one signed in as a teacher, one as a
student. Both should see each other, and Spring's log should show no `Galène refused Spring's pass`
or `connection to Galène ... failed` lines. A refused pass means the key differs between
`groups/ocs.json` and `GALENE_KEY`.

## Settings and their defaults

The defaults are in `application.properties`; set any of these in `.env` to change it. Only the first
three are needed to turn calls on.

| Setting | Default | What it changes |
|---|---|---|
| `calls.enabled` | `false` | Off: every `/api/calls` route answers 404 and no table is made. |
| `calls.galene.url` (`GALENE_URL`) | empty | Where browsers reach Galène. Empty: a pass request answers 503. |
| `calls.galene.key` (`GALENE_KEY`) | empty | The key Spring signs passes with, the same one as in `groups/ocs.json`. |
| `GALENE_TURN` | none | Galène's relay, `<public IP>:1194`. Read by Galène's container, not by Spring. |
| `calls.galene.group` | `ocs` | Galène's group that holds every call. |
| `calls.allowed-origins` | the Pages sites and local ports | Pages that may call `/api/calls`. |
| `calls.purposes` | `meeting,standup` | What a call can be for. |
| `calls.token-ttl-seconds` | `60` | How long a pass works for joining. |
| `calls.attendance-days` | `30` | Days attendance is kept before it is deleted at night. A call's record in its chat stays. |
| `calls.policy.supervisor-roles` | `ROLE_TEACHER,ROLE_ADMIN` | Who supervises, and may join any call. |
| `calls.policy.supervised-roles` | `ROLE_MENTOR` | Adults who need a supervisor in the call with students. |
| `calls.policy.minor-roles` | `ROLE_STUDENT` | Students. |
| `calls.policy.moderator-roles` | `ROLE_TEACHER,ROLE_ADMIN` | Who may pause, remove or end. |
| `calls.policy.supervisor-grace-seconds` | `0` | How long a mentor stays after the last teacher leaves. |
| `calls.policy.one-adult-one-minor` | `ALLOW_AND_LIST` | `REQUIRE_SECOND_ADULT` makes one adult alone with one student wait. |

A mentor on a capstone team waits until a teacher joins their call. `calls.policy.supervised-roles` is
the one setting that changes that: without `ROLE_MENTOR` in it, a mentor counts as a student. That is
a choice about students' safety for the school to make, so the default keeps the rule.

## Turning calls off

Set `calls.enabled=false` in `.env` and restart Spring: every `/api/calls` route answers 404 and
nothing runs. The tables stay and are unused; drop them with `DROP TABLE call_room` and
`DROP TABLE call_attendance` if calls are removed for good.

## Local development

Build Galène as in step 1, then, next to the binary, make a key as in step 2 and these two files,
with the key in place of `<key>`:

```bash
mkdir -p data groups
echo '{"allowOrigin": ["http://localhost:4500", "http://127.0.0.1:4500"]}' > data/config.json
echo '{"auto-subgroups": true, "autokick": true, "authKeys": [{"kty": "oct", "alg": "HS256", "k": "<key>"}]}' > groups/ocs.json
chmod 600 groups/ocs.json
```

Run it on plain HTTP, on this computer only, without the relay:

```bash
./galene -insecure -http 127.0.0.1:8443 -turn ""
```

Then set `GALENE_URL=http://127.0.0.1:8443`, `GALENE_KEY=<key>` and `CALLS_MEDIA=galene` in
Spring's `.env`.
