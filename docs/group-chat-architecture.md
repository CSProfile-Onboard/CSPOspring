# Group Chat Architecture Guide

## Overview

`mvc/groups` holds two connected features:

- **Groups:** named sets of people, with a course and a period. They hold the four course groups (CSA, CSP, CSH, CSSE) that Profile class selection syncs, the groups teachers make for teams, and the groups the course site's chats create.
- **Group chat:** each group has a chat. Messages go out live over a STOMP WebSocket and are stored in S3, not in SQL. The course site's class announcements and week chats are group chats.

This guide covers how the parts fit together, every route, where data lives, and what is known not to work yet. Direct messages are a separate package (`mvc/directmessages`).

| Area | Location | Notes |
|---|---|---|
| Java implementation | `src/main/java/com/open/spring/mvc/groups/` | 23 classes, listed below. |
| HTTP tests | `api/groups.http` | The REST routes, for the VS Code REST Client. |
| REST routes | `/api/groups/...`, `/api/groups/chat/...` | Any signed-in account (`/api/**` rule in `SecurityConfig`). |
| WebSocket | `/ws-chat` on port 8589 | STOMP over SockJS. Send to `/app/groups.chat`, subscribe to `/topic/group/{groupId}`. Direct messages share the socket on `/topic/dm/{conversationId}` (messages) and `/topic/dm/{conversationId}/status` (typing and read receipts), which only that conversation's participants can subscribe to. |
| Teacher pages | `/mvc/groups/...` | Thymeleaf pages in `templates/group/` (singular). |

## The parts, by role

The package follows the five standard parts (see `docs/announcement-architecture.md` for the smallest example), with more than one class in some roles.

| Part | Classes | What they do |
|---|---|---|
| REST controllers | `GroupsApiController`, `GroupChatApiController` | Groups, members and grades; chat history, unread counts and shared files. |
| WebSocket controller | `GroupChatWebSocketController` | Handles every event a client sends to `/app/groups.chat`. |
| MVC controller | `GroupsViewController` | The `/mvc/groups` teacher pages. |
| Entities | `Groups`, `GroupChatReadState`, `Submitter` | `Groups` is the `groups` table plus the `group_members` join table. It extends `Submitter`, shared with `Person`, so groups and people take ids from the same `submitter_seq`. `GroupChatReadState` remembers when each member last read each group. |
| Not entities | `GroupChatMessage`, `GroupChatEvent` | A stored chat message (one JSON line in S3), and the shape of every WebSocket event. |
| JPA repositories | `GroupsJpaRepository`, `GroupChatReadStateJpaRepository` | Group lookups by name, member and course; read states by group and person. |
| Services | `GroupChatService` | Reads and writes chat history and shared files in S3. |
| | `GroupChatRealtimeService` | Builds events and broadcasts them to `/topic/group/{groupId}`. |
| | `GroupChatIdentityService` | Resolves the signed-in account's uid and display name for a new message. |
| | `GroupChatPresenceService` | In memory: which WebSocket sessions are in which group. |
| | `GroupChatReadService` | Unread counts, by comparing message times with each member's last read. |
| | `ClassGroupMembershipService`, `CourseGroupProperties` | The four course groups and Profile's class sync (see `AGENTS.md`, Groups & realtime chat). |
| | `GroupsDetailsService` | Group lookups for the teacher pages. |
| WebSocket setup | `WebSocketBrokerConfig`, `ChatSocketIdentityInterceptor`, `ChatWebSocketPortConfig`, `ChatWebSocketPortFilter`, `GroupChatWebSocketEventListener` | The STOMP endpoint and broker, the login cookie read when a socket opens (for `DirectMessageTopicGuard` in `mvc/directmessages`), the second Tomcat connector on 8589, the rule that keeps `/ws-chat` on 8589 only, and leaving groups when a socket disconnects. |
| Table initializer | none | See Known issues: `group_chat_read_state` has no initializer. |

## How a message moves

```mermaid
flowchart LR
    subgraph Browser["Course site page"]
        Chat["announcement or week chat"]
    end
    subgraph Socket["WebSocket on port 8589"]
        Endpoint["/ws-chat STOMP endpoint"]
        WsController["GroupChatWebSocketController"]
        Broker["Simple broker /topic/group/id"]
    end
    subgraph Rest["REST on port 8585"]
        ChatApi["GroupChatApiController"]
        GroupsApi["GroupsApiController"]
    end
    subgraph Services["Services"]
        Realtime["GroupChatRealtimeService"]
        Identity["GroupChatIdentityService"]
        Presence["GroupChatPresenceService"]
        ReadSvc["GroupChatReadService"]
        Store["GroupChatService"]
    end
    subgraph Data["Storage"]
        S3[("S3: group name / messages.jsonl")]
        Sql[("SQL: groups, group_members, group_chat_read_state")]
    end
    Chat -->|"connect and subscribe"| Endpoint
    Chat -->|"send event to /app/groups.chat"| Endpoint
    Endpoint --> WsController
    WsController -->|"join, leave, typing"| Presence
    WsController -->|"sendMessage"| Realtime
    Chat -->|"history, unread, send"| ChatApi
    Chat -->|"find or create group"| GroupsApi
    ChatApi --> Realtime
    ChatApi --> ReadSvc
    Realtime -->|"who is sending"| Identity
    Realtime -->|"append message"| Store
    Store --> S3
    ReadSvc --> Store
    ReadSvc --> Sql
    GroupsApi --> Sql
    Realtime -->|"broadcast event"| Broker
    Broker -->|"every subscriber"| Chat
```

1. The page finds its group with `GET /api/groups/search?name=...` and creates it with `POST /api/groups` if it doesn't exist.
2. It loads history with `GET /api/groups/chat/{groupId}/messages`.
3. It opens a STOMP connection to `/ws-chat` on port 8589 and subscribes to `/topic/group/{groupId}`.
4. It sends events to `/app/groups.chat`. A new message is saved by appending a line to the group's file in S3 and broadcast as `sendMessageServer` to everyone subscribed, the sender included.

### WebSocket events

The client sends a `GroupChatEvent` JSON object whose `context` names the event. The server answers on `/topic/group/{groupId}` with the matching `...Server` context.

| Client `context` | Server broadcasts | Notes |
|---|---|---|
| `joinGroup` | `joinGroupServer` with `participants` | Adds the session to the group's presence. |
| `leaveGroup` | `leaveGroupServer` | Also happens when the socket disconnects. |
| `sendMessage` | `sendMessageServer` or `errorServer` | Fails today; see Known issues. |
| `sendFile` | `sendFileServer` or `errorServer` | Stores the file in S3 under the group. The broadcast names the file and its `size`, not its bytes. A `filename` that isn't a valid path (see Persistence) gets `errorServer`. |
| `typingStart`, `typingStop` | `typingStartServer`, `typingStopServer` | |
| `heartbeat` | `heartbeatServer` with `participants` | |
| anything else | `errorServer` | `Unsupported context`. |

Edits and deletes made through REST are broadcast too, as `editMessageServer` and `deleteMessageServer`. So are reactions, as `reactionsServer` with the `messageId` and the message's `reactions` after the change (see Reactions).

## REST operations

Every route needs a signed-in account (the JWT cookie from `POST /authenticate`); without one the answer is 401. No route checks for a teacher or admin role. Mentors are the exception: see [Mentors](#mentors).

### Groups (`GroupsApiController`)

| Method | Route | Operation |
|---|---|---|
| GET | `/api/groups` | Every group with its members |
| GET | `/api/groups/{id}` | One group |
| GET | `/api/groups/person/{personId}` | The groups a person belongs to |
| GET | `/api/groups/search?name=` | Groups whose name contains the text, ignoring case |
| POST | `/api/groups` | Create a group from `{name, period, course, memberIds}`; 201. Also creates its chat storage in S3. |
| POST | `/api/groups/bulk` | Create several groups from `{groups: [...]}` |
| PUT | `/api/groups/class-memberships` | Profile's class sync: `{classes: ["CSA", ...]}` for the signed-in account |
| PUT | `/api/groups/{id}` | Update the name, period and course |
| DELETE | `/api/groups/{id}` | Delete a group |
| POST | `/api/groups/{id}/members/{personId}` | Add a member |
| DELETE | `/api/groups/{id}/members/{personId}` | Remove a member |
| GET, PUT, POST, DELETE | `/api/groups/{id}/grades` | Read, replace, add to, or clear the group's grade entries (stored as JSON in `groups.gradesJson`) |

### Group chat (`GroupChatApiController`)

| Method | Route | Operation | Who |
|---|---|---|---|
| GET | `/api/groups/chat/{groupId}/messages` | The group's messages | Any signed-in account |
| POST | `/api/groups/chat/{groupId}/messages` | Send `{message, image}`; broadcasts it and returns the history as it was saved. 503 with `Retry-After` when S3 can't read or save the group's messages for now, and then it isn't broadcast (a save that timed out may still be stored, see Persistence) | Any signed-in account. The sender is the signed-in account. |
| PATCH | `/api/groups/chat/{groupId}/messages/{messageId}` | Edit a message; returns the history as it was saved, and 404 when no message has that id. 503 with `Retry-After` when S3 can't read or save the group's messages for now, and then it isn't broadcast (a save that timed out may still be stored, see Persistence) | Only its sender (403 otherwise) |
| DELETE | `/api/groups/chat/{groupId}/messages/{messageId}` | Delete a message; 404 when no message has that id, and then nothing is broadcast. 503 with `Retry-After` when S3 can't read or save the group's messages for now, and then it isn't broadcast (a save that timed out may still be stored, see Persistence) | Only its sender (403 otherwise) |
| GET | `/api/groups/chat/{groupId}/reactions` | Every reaction in the chat, as `{messageId: [{reaction, people: [{uid, name}]}]}` | Any signed-in account |
| PUT | `/api/groups/chat/{groupId}/messages/{messageId}/reactions/{reaction}` | Add your reaction (`like`, `love`, `haha`, `wow`, `sad`, `celebrate`); answers `{messageId, reactions}` and broadcasts `reactionsServer`. 400 for any other key, or a `messageId` that isn't a lowercase UUID | Any signed-in account |
| DELETE | `/api/groups/chat/{groupId}/messages/{messageId}/reactions/{reaction}` | Remove your reaction; the same answer and broadcast, and 200 even when it wasn't there | Any signed-in account |
| GET | `/api/groups/chat/unread` | `{total, unreadByGroup}` across your groups | You |
| POST | `/api/groups/chat/{groupId}/read` | Mark a group read | You |
| GET | `/api/groups/chat/{groupId}/files` | Shared files with who uploaded them, each with its bytes as `base64Data` | Any signed-in account |
| GET | `/api/groups/chat/{groupId}/files/index` | Shared files as `[{path, size, uploadedBy, uploadedAt}]`, sorted by path, without bytes | Any signed-in account |
| GET | `/api/groups/chat/{groupId}/files/content?path=` | One shared file's bytes (`application/octet-stream`, named by the last part of its path); 400 for a path that isn't valid, 404 when there is no such file | Any signed-in account |
| POST | `/api/groups/chat/{groupId}/files` | Upload `{filename, base64Data}`; 400 when `filename` isn't a valid path, 409 `{message, filename}` when a file is already shared at that path, 503 `{message, filename}` with `Retry-After` when S3 is unavailable for a moment, checking the path or writing the file. Broadcasts `sendFileServer` with `filename` and `size`, not the bytes | Any signed-in account |
| GET | `/api/groups/chat/analytics/{personId}` | Message and file counts across a person's groups | Any signed-in account |

## Mentors

A mentor is an account with `ROLE_MENTOR` and no teacher or admin role. Flask verifies mentors, and `POST /api/person/mentor/confirm` gives the role. A mentor never talks with a student privately, and the team manages its mentors. `MentorRules` holds every rule as a static method; `MentorAccess` loads what they need about a group (its members, through `GroupsJpaRepository.findMembersOf`, and whether it is a class group). A refusal answers 403 with `{"error": ..., "reason": ...}`; a page shows its own words for the reason. Requests from and about anyone else get the same answers as before, and skip the members query.

| Route | A mentor | Everyone else |
|---|---|---|
| `/api/groups/chat/{id}/messages` (read, send, edit, delete) and their reactions (`/reactions`, adding or taking one back), `/read`, `/files` (list, upload), `/files/index`, `/files/content`; `GET /api/groups/{id}`; the older `/api/chat/{groupId}` (read, post) | Only a group they are a member of, that isn't a class group and has at least 2 members who aren't mentors (`mentor_not_in_group`, `mentor_class_group`, `mentor_team_too_small`) | As before |
| `GET /api/groups/person/{personId}`, `GET /api/groups/chat/analytics/{personId}` | Only their own id (`mentor_cannot_manage`). Their own group list holds only the groups they may use | As before |
| `GET /api/groups`, `/search`, `POST /api/groups`, `/bulk`, `PUT` and `DELETE /api/groups/{id}`, `/{id}/grades` | Refused (`mentor_cannot_manage`) | As before, except that a new group's `memberIds` may hold a mentor only if its maker could add them |
| `PUT /api/groups/class-memberships` | Only an empty list, to leave every class group; any class is refused (`mentor_class_group`) | As before |
| `POST /api/groups/{id}/members/{personId}` | Refused, themselves included (`mentor_cannot_manage`) | Adding a mentor needs a member who isn't a mentor, or a teacher (`team_manages_mentors`), and a group a mentor may use. Adding anyone else: as before |
| `DELETE /api/groups/{id}/members/{personId}` | Only themselves, to leave (`mentor_cannot_manage`) | Removing a mentor needs a member who isn't a mentor, or a teacher (`team_manages_mentors`). Leaving: always |
| `POST /api/dm/conversations`, `/api/dm/conversations/{id}/messages` (send, edit, and adding or taking back a reaction), `POST /api/dm/conversations/{id}/typing`, and the UI Builder's `POST /api/ui-builder/published/{slug}/message-owner` | Refused (`mentor_no_direct_messages`) | Refused when the conversation would include a mentor. Reading old messages and deleting your own still work |

- A group response marks each member `"mentor": true` or `false`, so a page can list a team's mentors.
- `POST /api/groups/bulk` makes the other groups when one breaks a mentor rule, and lists that one under `errors` with the refusal's message (one bad group doesn't stop a teacher's batch), so its answer stays 200.
- Members are counted once each: a new group's `memberIds` may repeat an id, and the team size counts different people.
- If a team drops below 2 members who aren't mentors, its mentor loses the group until it is back to 2. Nobody is stopped from leaving. The mentor's unread count (`GET /api/groups/chat/unread`) leaves that group out too, as their own group list does, so the bell never points at a group they can't open.
- The socket follows the same rule: `GroupChatWebSocketController` drops a signed-in mentor's group events (send, file, join, typing, heartbeat) for a group they may not use. Leaving always works. A socket from Spring's own pages carries the roles of its sign-in, so only a mentor's events load their account; a role given after that sign-in counts from the next one.
- Not covered yet: anyone can still subscribe to `/topic/group/{id}` and read what is posted there live (see Known issues). A direct message topic already admits only that conversation's participants (`DirectMessageTopicGuard`).
- Tests: `./mvnw test -Dtest='*Mentor*Test'`.

## Persistence

| Data | Where | Notes |
|---|---|---|
| Groups and members | SQL: `groups`, `group_members`, and the shared `submitter` table | Ids come from `submitter_seq`, shared with `Person`. |
| Read states | SQL: `group_chat_read_state` (`group_id`, `person_id`, `last_read_at`) | One row per member per group. |
| Reactions | SQL: `message_reaction` (`chat_type`, `chat_id`, `message_id`, `person_id`, `reaction`), created at startup by `MessageReactionTableInitializer` | Shared with direct messages (`chat_type` is `DM` or `GROUP`). All five columns are the primary key, so a person leaves each reaction once on a message. Never stored in the group's S3 file. |
| Messages | S3: `<group name>/messages-images/messages.jsonl` | One JSON line per message: `id`, `author` (display name), `author_uid`, `message`, `date`, `image`, `edited`. |
| Shared files | S3: `<group name>/shared-files/` plus `shared-files-meta.json` for who uploaded each | A file shared from a folder keeps its folders: `filename` is a path like `project/src/Main.java` (`SharedFilePaths`: no `..`, `.` or empty names, nothing absolute, no backslashes or control characters, at most 512 characters and 255 per name). A shared file is never written over: the same path again is refused with 409, and so is an upload of a path another upload is writing at that moment (`sharesInFlight`, within one server), so two people sharing `notes.md` at once keep both files. The page then shares its copy under the next free name. A file goes up as one base64 string in JSON, so `JsonLimitsConfig` lets a JSON string be up to 50,000,000 characters, enough for a 35 MB file (Jackson's default of 20,000,000 stopped uploads at about 14 MB; nginx caps a request at 50 MB). The existence check is strict (`S3FileHandler.fileExistsOrThrow`): only S3's 404 reads as free, and any other failure to check refuses the upload rather than risk writing over a file. The write is strict too (`S3FileHandler.uploadFileOrThrow`): a failed write throws instead of answering null. When S3 timed out (its own `RequestTimeout` comes as a 400), couldn't be reached or answered with a 5xx (a throttle, an outage), checking or writing, that's a 503 with `Retry-After` (`SharedFileStorageUnavailableException`); S3 refusing the request (any other 4xx) or a bug here is a 500. Writes to the metadata file take a lock per group, so uploads that land together keep every name. |
| Presence | Memory only | Lost on restart; rebuilt as clients rejoin. |

- **History is keyed by group name, not id.** Renaming a group with `PUT /api/groups/{id}` leaves its history under the old name.
- **Without S3 settings** (AWS credentials, region and bucket), the server logs `S3 is disabled` at startup. Sends still broadcast live, but nothing is saved, so history and files come back empty, and an edit or delete answers 404 since there's no message to change. This is the normal state of a local server.
- **At every start, `StartupService` creates any missing chat files.** It checks each group and writes an empty messages file and `shared-files/` placeholder where they're missing; the four course groups that `ModelInit` seeds start with none. The check of the messages file is strict (`S3FileHandler.fileExistsOrThrow`), since an empty file written over the real one would erase the group's history: only S3's 404 means there is no file. Any other failure to check (a throttle, a 5xx, a timeout, S3 refusing it) is logged with the group's name and leaves that group as it is (the next start checks it again), and the other groups are still checked. The check holds the group's message lock, so a message sent while the server is starting isn't written over. Without S3 settings nothing is checked.
- **Every new message rewrites the whole file**, read then write. Sending, editing and deleting take one lock per group (`messageLocks` in `GroupChatService`), so two at once keep both changes. The lock only holds within one server: several servers writing the same bucket would need S3's conditional writes. Sending, editing and deleting read the file strictly (`S3FileHandler.decodeFileOrThrow`), since writing back an empty read would replace the whole history: only S3's 404 reads as no messages yet, and any other failure to read refuses the change. They save it strictly too (`S3FileHandler.uploadFileOrThrow`), so a change S3 didn't take isn't answered as saved. When S3 timed out (its own `RequestTimeout` comes as a 400), couldn't be reached or answered with a 5xx, reading or saving, that's a 503 with `Retry-After` (`MessagesStorageUnavailableException`), by the same rule as shared files; S3 refusing the request (any other 4xx) or a bug here gets the route's usual 400.
- **A shared file's bytes never go over the socket.** `sendFileServer` names the file and its size; a member downloads it from `/files/content`. Sending the bytes to every subscriber could overflow a session's 512 KB send buffer while another frame was queued, and Spring closes a session that overflows.
- **A shared file whose write timed out may still be stored.** S3 can store a file and then fail to answer, and the AWS SDK's own retries can fail too. The upload then answers 503 without a "shared by" record or a `sendFileServer` frame, and sharing it again finds the path taken (409), which the page handles like any other taken name.
- **A message whose save timed out may still be stored.** S3 can store the messages file and then fail to answer. The change then answers 503 and isn't broadcast, so a message stored that way shows only after a reload, and a send tried again shows up twice. An edit tried again makes the same change, so it lands once, and a delete tried again finds nothing and answers 404.
- **A line that doesn't read as a message is kept.** Loading the chat leaves it out and logs a warning, and a send, edit or delete writes it back as it was (`MessagesLine` in `GroupChatService`), so one bad line isn't lost the next time the file is saved. A message that can't be written as JSON refuses the change, and the route gives its usual 400, instead of being saved as `{}`.

## Reactions

People react to a message in a group chat or a direct message with one of six emoji. Spring stores the key, never the emoji: `like` 👍, `love` ❤️, `haha` 😂, `wow` 😮, `sad` 😢, `celebrate` 🎉. The list is `Reaction` in `mvc/reactions`, and Pages' Messages `reactions.js` lists the same keys in the same order, so change both together.

- A person can leave several reactions on one message, one of each. PUT adds yours and DELETE removes it. Both answer `{messageId, reactions}`, where `reactions` is `[{reaction, people: [{uid, name}]}]` in the list's order, with people sorted by name.
- Group chats use the three routes in the table above. A reaction never reads or writes the group's S3 file: checking that the message exists would mean downloading the whole file, images and all, on every click. So the `messageId` only has to be a lowercase UUID, like the ids Spring saves, and a reaction on a message that doesn't exist is never shown. Deleting a message removes its reactions, a DM's once the delete commits. If the database can't remove them, the delete still goes through and is broadcast, and the error is logged.
- Direct messages have the same three routes under `/api/dm/conversations/{id}`: `GET .../reactions`, and `PUT` or `DELETE .../messages/{messageId}/reactions/{reaction}`. Only the conversation's participants may use them (403 otherwise). A message from another conversation is 404, and a deleted one is 409. The change goes out on `/topic/dm/{id}` as `type: "reactions"`, with `id`, `conversationId` and `reactions`.
- A reaction is not a message. It sends no push notification, changes no unread count, and doesn't show up in search.
- `GroupChatEvent` and `DirectMessageEvent` carry `reactions` only on reaction frames (`@JsonInclude(NON_NULL)`), so every other frame is unchanged. The course chats ignore `reactionsServer`.

## Direct message typing and read receipts

Both go to `/topic/dm/{id}/status`, never to `/topic/dm/{id}`: a page treats every frame on the message topic as a message. A frame is `{type, conversationId, uid, name, lastReadMessageId, readAt}`, with `type` `typing` or `stopped-typing` (the last two null) or `read`.

| Method | Route | Operation | Who |
|---|---|---|---|
| POST | `/api/dm/conversations/{id}/typing` | Send a `typing` frame; 204, also when dropped. At most one per person per conversation every 2 s, tracked in memory, nothing stored | Participants, under the send rule, so none in a conversation that includes a mentor |
| DELETE | `/api/dm/conversations/{id}/typing` | Send a `stopped-typing` frame (the composer was emptied, the message sent or the conversation left); 204. Sent only after a `typing` frame went out, so a stop with nothing to stop says nothing. Posting a message also forgets the throttle, so the next keystroke shows at once | Participants |
| GET | `/api/dm/conversations/{id}/read-state` | `[{uid, name, lastReadMessageId, readAt}]` for every other participant; nulls for someone who has read nothing | Participants |

- A `read` frame goes out after the save commits, and only when a read marker moves forward: marking a conversation read, or sending in it. A mentor may still mark a conversation read, so that sends one too.
- `direct_message_read_state.last_read_at` holds the time. `ModelInit` adds the column at startup to a database made before it (`ddl-auto` is `none`, so Hibernate never would; without it sending, marking read and read-state answer 500), and includes it when it creates the table. `docs/migrations/2026-11-dm-last-read-at.sql` is the same statement, for adding it by hand. Rows saved before then keep null.
- Tests: `./mvnw test -Dtest='DirectMessage*Test'`.

## Group chat typing

`GroupChatTypingController` sends a group's typing frames from REST, under the signed-in account's name, so a page never chooses whose typing it shows. The frames are the socket's: `typingStartServer` and `typingStopServer` on `/topic/group/{groupId}`, with `sender` the account's name.

| Method | Route | Operation | Who |
|---|---|---|---|
| POST | `/api/groups/chat/{groupId}/typing` | Send `typingStartServer`; 204, also when dropped. At most one per person per group every 2 s (`GroupChatTypingService`, in memory, nothing stored); 404 for a group that doesn't exist | Signed in, under the mentor rule for groups |
| DELETE | `/api/groups/chat/{groupId}/typing` | Send `typingStopServer`, only after a start went out; 204 | Signed in |

- It is its own controller so `GroupChatApiController`'s constructor, which several tests build by hand, stays as it was.
- Tests: `./mvnw test -Dtest='GroupChatTypingServiceTest'`.

## Testing

- `api/groups.http`: open it in VS Code with the REST Client extension and run the requests in order. Set `baseUrl`, `adminUid` and `adminPassword` under `rest-client.environmentVariables` in the Git-ignored `.vscode/settings.json`. Never put passwords in the file. It creates a test group, adds you, sends and reads messages, checks unread counts, and deletes the group.
- **The WebSocket can't be tested from a `.http` file.** To check it, open a course page with a chat against a local server and watch the browser's Network panel (WS filter) for frames on `/topic/group/{id}`. Or connect any STOMP client to `ws://localhost:8589/ws-chat/websocket` (SockJS's raw WebSocket transport), send `CONNECT`, `SUBSCRIBE` to `/topic/group/{id}`, and `SEND` JSON events to `/app/groups.chat`. A `SUBSCRIBE` to `/topic/dm/{id}` or `/topic/dm/{id}/status` only goes through when the handshake carries a participant's `jwt_java_spring` cookie (a `Cookie` header) and an `Origin` header from the REST API's CORS list, such as `http://localhost:4500`. Without them, or for a wildcard subscription, a `/user/...` destination or a `SEND` to any `/topic/...` destination, the frame is dropped and the server logs a "refused" warning. Only the server publishes to topics; clients send through REST or `/app/groups.chat`. Run the socket's own tests with `./mvnw test '-Dtest=DirectMessageTopic*Test,ChatSocketIdentityInterceptorTest,WebSocketBrokerConfigTest'`.
- Reactions: `./mvnw test '-Dtest=GroupChatReactionTest,DirectMessageReactionTest,MessageReaction*Test,ReactionTest'`. They cover both chats' frames and status codes, that a group reaction never touches S3 and a DM reaction never sends a push, the summaries' order, the table's primary key on SQLite, and a delete whose reactions can't be removed.
- Run the chat regression tests with `./mvnw test '-Dtest=GroupChat*Test'`. They cover UID-based ownership, REST identity forwarding and unread counts. `GroupChatFilesTest` covers the file index, one-file downloads, the path rules, the bytes-free frame, uploads that land together, a path that is already shared, two uploads of one path at once, and a check that fails; `S3FileHandlerExistsTest` covers the strict check.
- `GroupChatServiceTest` covers two sends, an edit and a send, and a delete and a send landing at once.
- `GroupChatSendTest` sends through the controller to a real `S3FileHandler` over a stand-in S3 client: a read that fails, a read S3 refuses, a bug, a group with no messages file yet, and a server without S3. `S3FileHandlerDecodeTest` covers the strict read. Run the S3 handler tests with `./mvnw test '-Dtest=S3FileHandler*Test'`.
- `StartupServiceTest` runs the start-up check over a real `S3FileHandler` and a stand-in S3 client: checks that fail, a group that can't be checked among others, a group with no messages file yet, a group that has one, a server without S3, and a send during the check. Run it with `./mvnw test '-Dtest=StartupServiceTest'`.
- `GroupChatFilesTest` also covers a write that fails, including sharing again once S3 is back, and `S3FileHandlerUploadTest` covers the strict write.
- `GroupChatSendTest` also covers an upload that fails after a good read, and `GroupChatEditDeleteTest` covers edits and deletes whose read or upload fails, both through the controller over a stand-in S3 client.
- `GroupChatSendTest` and `GroupChatEditDeleteTest` also check that a send and an edit answer with the messages they saved, even when S3 fails right after.
- `GroupChatEditDeleteTest` also checks that a delete of a message that isn't saved answers 404 and tells no one, with or without S3 settings.
- `GroupChatMessagesFileTest` covers a line that doesn't read as a message, kept in place through a send, an edit and a delete and left out when the chat loads, and a message that can't be written.

## Known issues

These were each reproduced against a local server built from `master` on 2026-10-27, with #227 applied so that it compiles.

- **Sending a message over the WebSocket fails.** Since commit `27a58329` ("identity service delegation, remove client controlled sender"), `sendMessage` resolves the sender with `GroupChatIdentityService`, which reads Spring Security's context. Nothing puts the signed-in account into that context for WebSocket messages: `/ws-chat` is `permitAll`, and `ChatSocketIdentityInterceptor` reads the login cookie only for the direct message topic check, without setting a Principal. So every `sendMessage`, signed in or not, is answered with `errorServer` "Authentication required", and the message is neither saved nor broadcast. Sending with `POST /api/groups/chat/{groupId}/messages` works: the message is broadcast to every subscriber with the signed-in account's name. The course site's chats send over the WebSocket, so they are affected.
- **`group_chat_read_state` is never created on an existing database.** #225 added the `GroupChatReadState` entity, but nothing creates its table, and Hibernate runs with `ddl-auto=none`. On a database without the table, `POST /api/groups/chat/{groupId}/read` returns 500 (`no such table: group_chat_read_state`), and `GET /api/groups/chat/unread` fails the same way for anyone in a group. `direct_message_read_state` is created in `ModelInit`; this table needs the same.
- **The client chooses the name for presence and socket typing.** `joinGroup`, `typingStart` and `heartbeat` use the `sender` field the client sends, even from a socket that isn't signed in. Typing sent through `POST /api/groups/chat/{groupId}/typing` (see Group chat typing) uses the signed-in account's name; Messages (`/dm`) sends it that way.
- **No membership checks.** Any signed-in account that isn't a mentor can read and send in any group, list, download and upload its files, and manage any group, its members and its grades. The membership checks in `GroupChatApiController` are commented out. Mentors are checked: see [Mentors](#mentors). The older `/api/chat/{groupId}` (`ChatApiController`, its own `chat_history.jsonl` per group) does check: only a group's members, teachers and admins read it, and only members post.
- **Anyone can follow a group's socket topic.** `/ws-chat` is `permitAll`, so anyone, signed in or not, can subscribe to `/topic/group/{id}` and receive what is posted there live. `GroupChatWebSocketController` drops an event from a socket with no signed-in identity, and checks no membership for one that has one (mentors are checked: see [Mentors](#mentors)). Direct message topics are guarded (`DirectMessageTopicGuard`).
- **Edit and delete require the stored author uid.** The REST controller passes the authenticated account's uid through the realtime service; display names never establish ownership. Legacy messages without `author_uid` cannot be edited or deleted through these routes. Teachers cannot delete another account's message.
- **The first group created after a restart fails on SQLite.** `POST /api/groups` returns 500 with `SQLITE_BUSY_SNAPSHOT` the first time after the server starts; the next attempt works. This is the `GenerationType.AUTO` lock problem described under Assignment grading in `AGENTS.md`, here on `submitter_seq`. Not checked on MySQL.

## Change checklist

- Keep routes, event `context` names and JSON field names stable: the course site's chat pages depend on them. Change them together with the Pages client.
- New tables need a `CREATE TABLE IF NOT EXISTS` that runs at startup, because Hibernate runs with `ddl-auto=none`.
- Reaction keys change in `Reaction` and in Pages' Messages `reactions.js` together.
- Anything that needs to know who is sending must work over both REST and the WebSocket, or send through REST.
- Update this guide and `api/groups.http` when routes, events or storage change. `README.md` and `AGENTS.md` link here.
