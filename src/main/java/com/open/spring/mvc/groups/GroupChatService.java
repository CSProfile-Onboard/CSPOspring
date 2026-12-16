package com.open.spring.mvc.groups;

import java.io.BufferedReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.S3uploads.S3FileHandler;
import com.open.spring.mvc.calls.CallRecord;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.s3.model.S3Exception;

@Service
@RequiredArgsConstructor
@Slf4j
public class GroupChatService {
    private static final String MESSAGES_FILE = "messages-images/messages.jsonl";
    private static final String SHARED_FILES_PREFIX = "shared-files/";
    private static final String SHARED_FILES_META = "shared-files-meta.json";
    // S3's error code when a connection was too slow: a 400, but the AWS SDK retries it like a 5xx.
    private static final String S3_REQUEST_TIMEOUT = "RequestTimeout";

    private final S3FileHandler s3FileHandler;
    private final ObjectMapper objectMapper;

    // One lock per group for its messages file. Sending, editing and deleting each read the
    // whole file, change it and write it back, so two at once would both change the same old
    // copy and the later write would drop the other's change. This keeps them apart within
    // this server only; several servers would need S3's conditional writes instead.
    private final Map<String, Object> messageLocks = new ConcurrentHashMap<>();

    // One lock per group for the "shared by" sidecar, which is read, changed and written
    // back on every upload: a folder shared from the page uploads several files at once,
    // and without this the last write would drop the others' attribution.
    private final Map<String, Object> fileMetaLocks = new ConcurrentHashMap<>();

    // Every [group, path] being written right now. Two uploads of one path at once would both
    // find it free and the later would replace the earlier, so the second is refused while the
    // first is held here (within this server). A pair, not "group/path": group "a/b" sharing
    // "c" and group "a" sharing "b/c" would read the same.
    private final Set<List<String>> sharesInFlight = ConcurrentHashMap.newKeySet();

    /** One shared file as the Files list shows it: no bytes, just what to show and fetch. */
    public record SharedFile(String path, long size, String uploadedBy, String uploadedAt) {
    }

    public void initGroupStorage(String groupName) {
        // Create empty messages.jsonl file
        String emptyBase64 = Base64.getEncoder().encodeToString(new byte[0]);
        s3FileHandler.uploadFile(emptyBase64, MESSAGES_FILE, groupName);

        // Create shared-files/ folder (S3 uses a zero-byte placeholder to represent an empty folder)
        s3FileHandler.uploadFile(emptyBase64, SHARED_FILES_PREFIX, groupName);
    }

    /**
     * Creates the group's empty messages file and shared-files/ folder if they're missing.
     * Strict for the messages file: only S3's 404 means missing, and a check that failed
     * throws without writing, since an empty file written over the real one would erase the
     * group's history.
     */
    public void ensureGroupStorageExists(String groupName) {
        // Without S3 settings nothing is stored, so there's nothing to check.
        if (!s3FileHandler.isConfigured()) {
            return;
        }

        // Check if messages.jsonl exists, if not, create it. Under the group's message lock,
        // so a message sent between the check and the write isn't lost under the empty file.
        synchronized (messageLocks.computeIfAbsent(groupName, name -> new Object())) {
            if (!s3FileHandler.fileExistsOrThrow(groupName, MESSAGES_FILE)) {
                String emptyBase64 = Base64.getEncoder().encodeToString(new byte[0]);
                s3FileHandler.uploadFile(emptyBase64, MESSAGES_FILE, groupName);
            }
        }

        // Check if shared-files/ folder exists, if not, create it. Its placeholder is empty,
        // so writing it again loses nothing.
        if (!s3FileHandler.fileExists(groupName, SHARED_FILES_PREFIX)) {
            String emptyBase64 = Base64.getEncoder().encodeToString(new byte[0]);
            s3FileHandler.uploadFile(emptyBase64, SHARED_FILES_PREFIX, groupName);
        }
    }

    public List<GroupChatMessage> getMessages(String groupName) {
        return parseMessages(groupName, s3FileHandler.decodeFile(groupName, MESSAGES_FILE));
    }

    /**
     * One line of a group's messages file: a message, or a line that didn't read as one, kept
     * as it was so that saving the file again doesn't drop it.
     */
    private record MessagesLine(GroupChatMessage message, String unreadable) {
        static MessagesLine of(GroupChatMessage message) {
            return new MessagesLine(message, null);
        }
    }

    /**
     * The group's messages file, line by line, for a send, an edit or a delete, which write the
     * whole file back. Strict: a read that failed throws rather than reading as an empty chat,
     * which a send would save over the history and an edit or delete would answer as "not
     * found". Only S3's 404 means no messages yet. S3 being unavailable for a moment (see
     * isUnavailable) throws MessagesStorageUnavailableException; anything else goes up as it is.
     */
    private List<MessagesLine> readMessagesOrThrow(String groupName) {
        String base64Data;
        try {
            base64Data = s3FileHandler.decodeFileOrThrow(groupName, MESSAGES_FILE);
        } catch (RuntimeException e) {
            // Logged for every failure: the route answers a refused read or a bug without logging it.
            log.warn("Could not read the messages of group {}", groupName, e);
            if (!isUnavailable(e)) {
                // S3 refused the request (no permission, a bad key) or a bug here: waiting won't fix that.
                throw e;
            }
            throw new MessagesStorageUnavailableException(e);
        }
        return parseLines(groupName, base64Data);
    }

    /**
     * Saves the group's whole messages file: each message as JSON, and each line that didn't
     * read as a message as it was. Strict: a write that failed throws, so a send, an edit or a
     * delete isn't answered as saved when it wasn't. S3 being unavailable for a moment (see
     * isUnavailable) throws MessagesStorageUnavailableException; anything else goes up as it is.
     * Without S3 settings nothing is stored, and the chat still works live.
     */
    private void writeMessagesOrThrow(String groupName, List<MessagesLine> lines) {
        if (!s3FileHandler.isConfigured()) {
            return;
        }
        String jsonl = lines.stream()
                .map(line -> line.message() != null ? toJson(line.message()) : line.unreadable())
                .collect(Collectors.joining("\n"));
        String base64Data = Base64.getEncoder().encodeToString(jsonl.getBytes(StandardCharsets.UTF_8));
        try {
            s3FileHandler.uploadFileOrThrow(base64Data, MESSAGES_FILE, groupName);
        } catch (RuntimeException e) {
            // A write that timed out may still be stored (S3 lost its answer), so a send tried
            // again can show up twice. That's easier to see and fix than a message lost quietly.
            log.warn("Could not save the messages of group {}", groupName, e);
            if (!isUnavailable(e)) {
                // S3 refused the request (no permission, a bad key) or a bug here: waiting won't fix that.
                throw e;
            }
            throw new MessagesStorageUnavailableException(e);
        }
    }

    private List<GroupChatMessage> parseMessages(String groupName, String base64Data) {
        return messagesOf(parseLines(groupName, base64Data));
    }

    private static List<GroupChatMessage> messagesOf(List<MessagesLine> lines) {
        return lines.stream()
                .map(MessagesLine::message)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(ArrayList::new));
    }

    private static GroupChatMessage find(List<MessagesLine> lines, String messageId) {
        return messagesOf(lines).stream()
                .filter(m -> messageId.equals(m.getId()))
                .findFirst()
                .orElse(null);
    }

    private List<MessagesLine> parseLines(String groupName, String base64Data) {
        if (base64Data == null || base64Data.isBlank()) {
            return new ArrayList<>();
        }

        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(base64Data);
        } catch (IllegalArgumentException e) {
            log.warn("Invalid base64 data for group {} messages.", groupName, e);
            return new ArrayList<>();
        }

        String jsonl = new String(decoded, StandardCharsets.UTF_8);
        if (jsonl.isBlank()) {
            return new ArrayList<>();
        }

        List<MessagesLine> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new StringReader(jsonl))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                try {
                    lines.add(MessagesLine.of(objectMapper.readValue(line, GroupChatMessage.class)));
                } catch (Exception e) {
                    // Left out of the chat, but kept in the file: a save writes it back as it is.
                    log.warn("Keeping an unreadable message line of group {} as it is: {}", groupName, line, e);
                    lines.add(new MessagesLine(null, line));
                }
            }
        } catch (Exception e) {
            log.warn("Failed reading messages for group {}", groupName, e);
        }

        return lines;
    }

    public List<GroupChatMessage> addMessage(String groupName, GroupChatMessage message) {
        synchronized (messageLocks.computeIfAbsent(groupName, name -> new Object())) {
            List<MessagesLine> lines = readMessagesOrThrow(groupName);
            lines.add(MessagesLine.of(message));
            writeMessagesOrThrow(groupName, lines);
            return messagesOf(lines);
        }
    }

    /**
     * Edits a message and returns the group's messages as saved, or nothing when no message
     * with that id is in this group. Throws {@link SecurityException} unless the authenticated
     * requester's uid matches the stored author uid. Legacy messages without an author uid
     * cannot be edited, and neither can a call's record (CallRecord); an edit can't add one.
     */
    public Optional<List<GroupChatMessage>> editMessage(String groupName, String messageId, String newMessage, String requesterUid) {
        if (messageId == null) return Optional.empty();
        if (CallRecord.isIn(newMessage)) {
            throw new IllegalArgumentException("A message can't hold a call's record");
        }
        synchronized (messageLocks.computeIfAbsent(groupName, name -> new Object())) {
            List<MessagesLine> lines = readMessagesOrThrow(groupName);
            GroupChatMessage target = find(lines, messageId);
            if (target == null) {
                return Optional.empty();
            }
            if (requesterUid == null || !requesterUid.equals(target.getAuthor_uid())) {
                throw new SecurityException("Not the message sender");
            }
            if (CallRecord.isRecord(target.getMessage())) {
                throw new SecurityException("A call's record can't be changed");
            }
            target.setMessage(newMessage);
            target.setEdited(true);
            writeMessagesOrThrow(groupName, lines);
            return Optional.of(messagesOf(lines));
        }
    }

    /**
     * Deletes a message and returns whether one with that id was in this group. Same ownership
     * rule as {@link #editMessage}; throws {@link SecurityException} on mismatch, and for a call's record.
     */
    public boolean deleteMessage(String groupName, String messageId, String requesterUid) {
        if (messageId == null) return false;
        synchronized (messageLocks.computeIfAbsent(groupName, name -> new Object())) {
            List<MessagesLine> lines = readMessagesOrThrow(groupName);
            GroupChatMessage target = find(lines, messageId);
            if (target == null) return false;
            if (requesterUid == null || !requesterUid.equals(target.getAuthor_uid())) {
                throw new SecurityException("Not the message sender");
            }
            if (CallRecord.isRecord(target.getMessage())) {
                throw new SecurityException("A call's record can't be deleted");
            }

            lines.removeIf(line -> line.message() == target);
            writeMessagesOrThrow(groupName, lines);
            return true;
        }
    }

    public List<Map<String, String>> listSharedFiles(String groupName) {
        String prefix = groupName + "/" + SHARED_FILES_PREFIX;
        List<String> keys = s3FileHandler.listFiles(prefix);

        List<String> filenames = keys.stream()
                .map(key -> key.substring(prefix.length()))
                .filter(name -> !name.isEmpty())
                .collect(Collectors.toList());

        Map<String, Map<String, String>> meta = readFileMeta(groupName);

        List<Map<String, String>> files = new ArrayList<>();
        for (String filename : filenames) {
            Map<String, String> fileEntry = new HashMap<>();
            fileEntry.put("filename", filename);
            String base64Data = s3FileHandler.decodeFile(groupName, SHARED_FILES_PREFIX + filename);
            fileEntry.put("base64Data", base64Data);
            // Empty rather than absent for a file shared before uploads were attributed,
            // so the page has one shape to render.
            Map<String, String> entry = meta.getOrDefault(filename, Map.of());
            fileEntry.put("uploadedBy", entry.getOrDefault("uploadedBy", ""));
            fileEntry.put("uploadedAt", entry.getOrDefault("uploadedAt", ""));
            files.add(fileEntry);
        }
        return files;
    }

    /**
     * Every file shared with a group, by path, with its size and who shared it, without
     * reading any file's bytes. The folder placeholder (an empty name) is left out.
     */
    public List<SharedFile> sharedFileIndex(String groupName) {
        String prefix = groupName + "/" + SHARED_FILES_PREFIX;
        Map<String, Map<String, String>> meta = readFileMeta(groupName);
        List<SharedFile> files = new ArrayList<>();
        s3FileHandler.listFileSizes(prefix).forEach((key, size) -> {
            String path = key.substring(prefix.length());
            if (path.isEmpty()) return;
            Map<String, String> entry = meta.getOrDefault(path, Map.of());
            files.add(new SharedFile(path, size == null ? 0 : size,
                    entry.getOrDefault("uploadedBy", ""), entry.getOrDefault("uploadedAt", "")));
        });
        files.sort((a, b) -> a.path().compareTo(b.path()));
        return files;
    }

    /** One shared file's bytes, or null when the group has no file at that path. */
    public byte[] readSharedFile(String groupName, String path) {
        if (!s3FileHandler.fileExists(groupName, SHARED_FILES_PREFIX + path)) {
            return null;
        }
        String base64Data = s3FileHandler.decodeFile(groupName, SHARED_FILES_PREFIX + path);
        if (base64Data == null) {
            return null;
        }
        try {
            return Base64.getDecoder().decode(base64Data);
        } catch (IllegalArgumentException e) {
            log.warn("Shared file {} in group {} is not valid base64", path, groupName, e);
            return null;
        }
    }

    /**
     * Stores a shared file, never over one already there: that throws SharedFileExistsException.
     * When S3 is unavailable for a moment, checking the path or writing the file, it throws
     * SharedFileStorageUnavailableException.
     */
    public String uploadSharedFile(String groupName, String filename, String base64Data, String uploadedBy) {
        List<String> key = List.of(groupName, filename);
        if (!sharesInFlight.add(key)) {
            throw new SharedFileExistsException(filename);
        }
        try {
            if (isAlreadyShared(groupName, filename)) {
                throw new SharedFileExistsException(filename);
            }
            String result = store(groupName, filename, base64Data);
            recordFileMeta(groupName, filename, uploadedBy);
            return result;
        } finally {
            sharesInFlight.remove(key);
        }
    }

    /**
     * Whether a file is stored at this path. Strict: a check that failed throws, rather than
     * reading as a free path. S3 being unavailable throws SharedFileStorageUnavailableException;
     * anything else goes up as it is.
     */
    private boolean isAlreadyShared(String groupName, String path) {
        try {
            return s3FileHandler.fileExistsOrThrow(groupName, SHARED_FILES_PREFIX + path);
        } catch (SdkClientException | S3Exception e) {
            if (!isUnavailable(e)) {
                throw e;
            }
            log.warn("Could not check whether {} is shared in group {}", path, groupName, e);
            throw new SharedFileStorageUnavailableException(path, e);
        }
    }

    /**
     * Writes a shared file's bytes. S3 being unavailable throws
     * SharedFileStorageUnavailableException; any other failure fails the upload as it always has.
     */
    private String store(String groupName, String path, String base64Data) {
        try {
            return s3FileHandler.uploadFileOrThrow(base64Data, SHARED_FILES_PREFIX + path, groupName);
        } catch (RuntimeException e) {
            // A write that timed out may still be stored (S3 lost its answer). Sharing it again
            // then gets a 409, which the page handles like any other taken name.
            log.warn("Could not store {} in group {}", path, groupName, e);
            if (isUnavailable(e)) {
                throw new SharedFileStorageUnavailableException(path, e);
            }
            throw new IllegalStateException("Upload failed", e);
        }
    }

    /**
     * S3 out of reach (a timeout, no connection), answering a 5xx (a throttle, an outage) or
     * timing out the request itself (RequestTimeout, which comes as a 400): something to wait
     * out. Any other 4xx is S3 refusing the request (no permission, a bad key), which waiting
     * won't fix, and anything else is a fault here.
     */
    private static boolean isUnavailable(RuntimeException e) {
        if (e instanceof SdkClientException) {
            return true;
        }
        if (e instanceof S3Exception answered) {
            AwsErrorDetails details = answered.awsErrorDetails();
            return answered.statusCode() >= 500
                    || (details != null && S3_REQUEST_TIMEOUT.equals(details.errorCode()));
        }
        return false;
    }

    // ---------------------------------------------------------------------------
    // Who shared a file.
    //
    // The object store holds bytes under a key and nothing else, so attribution lives
    // in a sidecar JSON map of filename -> { uploadedBy, uploadedAt }. It deliberately
    // sits beside shared-files/ rather than inside it: listSharedFiles() lists that
    // prefix, so a metadata file kept there would show up as a shared file itself.
    // ---------------------------------------------------------------------------

    private Map<String, Map<String, String>> readFileMeta(String groupName) {
        String base64Data = s3FileHandler.decodeFile(groupName, SHARED_FILES_META);
        if (base64Data == null || base64Data.isBlank()) {
            return new HashMap<>();
        }
        try {
            String json = new String(Base64.getDecoder().decode(base64Data), StandardCharsets.UTF_8);
            if (json.isBlank()) {
                return new HashMap<>();
            }
            return objectMapper.readValue(json, new TypeReference<Map<String, Map<String, String>>>() {});
        } catch (Exception e) {
            // Attribution is not worth failing a file listing over.
            log.warn("Could not read shared-file metadata for group {}", groupName, e);
            return new HashMap<>();
        }
    }

    private void recordFileMeta(String groupName, String filename, String uploadedBy) {
        synchronized (fileMetaLocks.computeIfAbsent(groupName, name -> new Object())) {
            writeFileMeta(groupName, filename, uploadedBy);
        }
    }

    private void writeFileMeta(String groupName, String filename, String uploadedBy) {
        try {
            Map<String, Map<String, String>> meta = readFileMeta(groupName);
            Map<String, String> entry = new HashMap<>();
            entry.put("uploadedBy", uploadedBy == null ? "" : uploadedBy);
            entry.put("uploadedAt", Instant.now().toString());
            meta.put(filename, entry);

            String json = objectMapper.writeValueAsString(meta);
            s3FileHandler.uploadFile(
                    Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8)),
                    SHARED_FILES_META, groupName);
        } catch (Exception e) {
            log.warn("Could not record who shared {} in group {}", filename, groupName, e);
        }
    }

    public String downloadSharedFile(String groupName, String filename) {
        return s3FileHandler.decodeFile(groupName, SHARED_FILES_PREFIX + filename);
    }

    public Map<String, Object> getUserAnalytics(String personName, List<Groups> groups) {
        Map<String, Object> analytics = new HashMap<>();
        List<Map<String, Object>> groupAnalyticsList = new ArrayList<>();

        int totalMessagesSent = 0;
        int totalMessagesWithImages = 0;
        int totalSharedFiles = 0;

        for (Groups group : groups) {
            String groupName = group.getName();
            List<GroupChatMessage> messages = getMessages(groupName);

            List<GroupChatMessage> userMessages = messages.stream()
                    .filter(m -> personName.equals(m.getAuthor()))
                    .collect(Collectors.toList());

            int messagesSent = userMessages.size();
            int messagesWithImages = (int) userMessages.stream()
                    .filter(m -> m.getImage() != null && !m.getImage().isBlank())
                    .count();

            List<Map<String, String>> sharedFiles = listSharedFiles(groupName);
            int sharedFilesCount = sharedFiles.size();

            Map<String, Object> groupEntry = new HashMap<>();
            groupEntry.put("groupId", group.getId());
            groupEntry.put("groupName", groupName);
            groupEntry.put("messagesSent", messagesSent);
            groupEntry.put("messagesWithImages", messagesWithImages);
            groupEntry.put("sharedFilesCount", sharedFilesCount);
            groupAnalyticsList.add(groupEntry);

            totalMessagesSent += messagesSent;
            totalMessagesWithImages += messagesWithImages;
            totalSharedFiles += sharedFilesCount;
        }

        analytics.put("totalGroups", groups.size());
        analytics.put("totalMessagesSent", totalMessagesSent);
        analytics.put("totalMessagesWithImages", totalMessagesWithImages);
        analytics.put("totalSharedFiles", totalSharedFiles);
        analytics.put("groupAnalytics", groupAnalyticsList);

        return analytics;
    }

    private String toJson(GroupChatMessage message) {
        try {
            return objectMapper.writeValueAsString(message);
        } catch (Exception e) {
            // Writing "{}" instead would replace the message in the file with nothing.
            log.warn("Could not write message {} of a group chat", message.getId(), e);
            throw new IllegalStateException("Could not write message " + message.getId(), e);
        }
    }
}
