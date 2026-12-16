# Help Desk Architecture Guide

## Overview

The Help Desk is peer mentoring for lessons. A student asks about **a part of a lesson or its assignment**: a section such as "Popcorn Hack 1", the homework submission, or "something else in this lesson". The request also gives a description and an urgency. Classmates browse open requests and volunteer, and the volunteer is matched with the student in a private direct message. Each request moves through **Open → Matched → Resolved**. A matched request can be released back to Open. A student keeps a helper profile listing the lessons and assignments they are strong in, the courses they can help with, and whether they are available.

Pages draws it (`_projects/systems/help-desk/` in pages, behind a Help button in the Course Viewer's toolbar and at `/help-desk/`). This package stores requests and profiles, applies every rule, and opens the conversation.

## The parts

| Class | Role |
|---|---|
| `HelpDeskRules` | Plain rules with no database. Cleans and limits a request and a profile, keeps only the path of a lesson address, picks the status filter, and writes the helper's first message (the student's words HTML-escaped and cut to 280 characters). |
| `HelpRequestEntity` | One row of `help_desk_request`. Uses `@Version` so two volunteers can't both claim a request. |
| `HelperProfileEntity` | One row of `help_desk_helper`, keyed by uid. Strengths and courses are stored one per line. |
| `HelpRequestJpaRepository`, `HelperProfileJpaRepository` | Lists for the board, "mine" and the available helpers. |
| `HelpDeskService` | Every read and write, and who may do each one. Announces each change on `/topic/help-desk` after it commits. |
| `HelpDeskMatcher` | Volunteering. Checks the mentor rule, claims the request, opens or reuses the direct message, records it, then sends the helper's first message in its own transaction. Undoes the claim if the conversation can't open. |
| `HelpDeskViews` | The JSON shapes: `RequestView`, `MineView`, `HelperView` and the socket's `ChangeEvent`. |
| `HelpDeskApiController` | Turns HTTP into service calls. A rule violation is answered as `{"error": "..."}`, and a mentor refusal as `{"error", "reason"}`. |
| `HelpDeskTableInitializer` | Creates both tables at startup (`ddl-auto` is `none`). |

## Routes

Every route needs a signed-in account (401 otherwise). The person is always the signed-in account, never a request field.

| Method | Route | Operation |
|---|---|---|
| GET | `/api/help-desk/requests?status=&course=&lesson=` | The board. `status` is `open` (the default), `matched`, `resolved` or `all`. `lesson` takes a full address or a path. Open requests are listed most urgent first, then longest waiting. At most 200. |
| GET | `/api/help-desk/requests/mine` | `{requested, helping}`: what you asked, and what you volunteered for. |
| POST | `/api/help-desk/requests` | Ask: `{lessonUrl, lessonTitle, course, part, description, urgency}`. Answers 201. 409 if you already have 5 open requests. |
| POST | `/api/help-desk/requests/{id}/volunteer` | Match yourself as the helper and get the request back with its `conversationId`. 409 for your own request, one that isn't open, or two volunteers at once. 403 `mentor_no_direct_messages` when either person is a mentor. 503 when the conversation can't open (the request goes back to open). |
| POST | `/api/help-desk/requests/{id}/resolve` | The requester (open or matched) or the helper (matched). Counts toward the helper's `helpedCount`. |
| POST | `/api/help-desk/requests/{id}/release` | Matched back to Open, by the requester or the helper. The conversation stays in Messages. |
| DELETE | `/api/help-desk/requests/{id}` | Withdraw. Requester only, while it is still open. |
| GET, PUT | `/api/help-desk/profile` | Your helper profile: `{bio, expertise[], courses[], available}`. At most 12 strengths of 80 characters each, and a 300-character bio. |
| GET | `/api/help-desk/helpers?course=` | Available helpers, most help given first. |

- A `conversationId` is shown only to the requester and the helper.
- Limits: part ≤ 120 characters, description 10–1000, lesson title ≤ 200, lesson path ≤ 512, course `[a-z0-9-]{1,16}`, urgency `low`, `normal` (the default) or `high`.

## Notifications

- **The match.** The helper's first message goes through `DirectMessageService.postMessage`, so the requester gets a Messages unread count, the navbar's DM bell and a web push, as for any direct message.
- **Live board.** `/topic/help-desk` carries `{type: "help-request", id, status, course, lessonUrl}` (status `removed` for a withdrawal) after each change commits. The frame names no person and quotes nothing, so the topic is open like the group topics. Pages reloads its lists when a frame arrives.
- **What changed.** The page remembers, per account in localStorage, the status it last showed for each of your requests, and counts the ones that changed on the Help button.

## Tables

`help_desk_request` (`id` UUID text, `version`, requester and helper uid and name, `lesson_url`, `lesson_title`, `course`, `part`, `description`, `urgency`, `status`, `conversation_id`, and `created_at`, `updated_at`, `matched_at`, `resolved_at` in epoch ms) and `help_desk_helper` (`uid`, `version`, `name`, `bio`, `expertise`, `courses`, `available`, `helped_count`, `updated_at`). Both are created by `HelpDeskTableInitializer` with `CREATE TABLE IF NOT EXISTS`.

## Testing

`./mvnw test -Dtest='HelpDesk*Test'`:

- `HelpDeskRulesTest` covers the limits, the lesson path and the first message.
- `HelpDeskServiceTest` covers every step over in-memory repositories: who may take it, what it stores, the board's order and filters, and what it announces.
- `HelpDeskMatcherTest` covers the match, the mentor refusal and undoing the claim.
- `HelpDeskTableInitializerTest` runs on in-memory SQLite.
