# Personal GitHub Gist tokens

Users connect a GitHub token through Profile Settings. Spring encrypts it using
AES-256-GCM with fresh random nonces and authenticated person IDs. New Gists use
only the logged-in user's credential; there is no shared creation fallback.
GitHub identity may differ from OCS UID. Gists are unlisted, not private: anyone
with the URL can read them. Existing links remain readable without author tokens.
The optional legacy server token is used only for reads and API rate limits.

Configure `GIST_TOKEN_ENCRYPTION_KEY` once in the ignored Spring `.env`, using
base64 encoding of exactly 32 random bytes (`openssl rand -base64 32`). Preserve
and privately back up this key across deployments; never commit it. Missing or
invalid keys disable the feature without stopping other application features.
Rotation requires explicit re-encryption or user reconnection, not automatic
key generation. Never reset the database for this feature. Deploy Spring first.

The additive SQLite/MySQL startup migration creates `gist_connections` when
absent. Its ciphertext is omitted from JSON exports and profile responses. Raw
database backups still contain ciphertext and require protection.

Authenticated GET/PUT/DELETE `/api/gist-connection` always resolve the owner from
the session, never a submitted person ID. PUT validates `/user` before replacing
the existing credential. Classic tokens require gist scope; fine-grained tokens
require Gists write. Identity validation alone does not establish write permission.
Write operations also require a trusted Origin and `X-Origin: client` header.
Disconnect removes OCS storage, not GitHub authorization; revocation is separate.

Automated verification: Java 21 compilation and 125 Spring tests passed,
including isolated encryption, user scoping, replacement, GitHub error handling,
SQLite migration, export exclusion and origin checks. Tests mock GitHub and use
an isolated in-memory database; they do not create real Gists or submissions.
The local backend returns JSON 401 for anonymous connection requests.
The user reported successful local connection and submission testing. Live
two-user ownership verification and production acceptance remain separate checks.

## Lesson Builder files (`/api/lesson-files`)

The Lesson Builder editor in Pages opens and saves lessons in the student's own fork
with the same stored token; the token never reaches the browser.
`GET /fork?repo=pages` checks that `<github login>/<repo>` is a fork of
Open-Coding-Society/pages and lists its branches; `GET /lessons?repo&branch` lists
the branch's lesson files; `GET /file?repo&branch&path` returns `{path, sha, content}`;
`PUT /file` with `{repo, branch, path, content, sha, message}` commits one file. The
owner is always the login saved with the token, never a request value. Paths must
be `_projects/<category>/<project>/(notebooks|docs)/<name>.(ipynb|md)`, so the token
can't change workflows or config through this API. A save sends the sha the student
opened: if the file changed on GitHub since, GitHub answers 409 and the editor
offers to reopen or save under another name. Without a sha it only creates, and an
existing file answers `LESSON_FILE_EXISTS`. Saving needs Contents write on the fork
(fine-grained) or `public_repo` (classic); a gist-only token can read but its save
answers `LESSON_PERMISSION_REQUIRED` with how to replace it. `PUT` needs the same
trusted Origin and `X-Origin: client`. Tests: `LessonFileRulesTest`,
`GitHubContentsClientTest`, `LessonFileServiceTest`, `PermissionsPolicyTest`.

## Local worktree setup

Keep feature worktrees in a persistent directory, not `/tmp`. Ignored configuration,
database files and dependencies do not follow Git worktrees automatically. This
local worktree links the existing Spring `.env` and SQLite files rather than
creating a fresh database. Pages reuses the existing virtual environment and gems.
Neither local links nor secrets belong in commits.
