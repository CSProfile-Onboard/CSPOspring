package com.open.spring.mvc.directmessages;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.PageRequest;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.open.spring.mvc.calls.CallRecord;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.push.PushNotificationService;
import com.open.spring.mvc.reactions.ChatType;
import com.open.spring.mvc.reactions.MessageReactionService;
import com.open.spring.mvc.reactions.Reaction;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Business logic for direct messages: finding/creating conversations, checking
 * who's allowed to see one, and saving + broadcasting new messages. Kept out of
 * the controller so DirectMessageApiController only has to handle HTTP concerns
 * (this mirrors GroupChatApiController -> GroupChatService/GroupChatRealtimeService).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DirectMessageService {

    public static final String DM_TOPIC_PREFIX = "/topic/dm/";
    /** Typing and read frames go to the conversation's topic plus this; DirectMessageTopicGuard allows it. */
    public static final String STATUS_TOPIC_SUFFIX = "/status";
    public static final int MAX_BODY_LENGTH = 2000; // matches @Column(length = 2000) on DirectMessage.body
    public static final int MIN_SEARCH_LENGTH = 2;
    public static final int MAX_SEARCH_LENGTH = 100;
    public static final int MAX_SEARCH_RESULTS = 50;
    /** How many database matches one search reads before checking their plain text. */
    private static final int SEARCH_CANDIDATE_LIMIT = 200;
    /** Typing signals: at most one per person per conversation in this window. */
    public static final long TYPING_THROTTLE_MILLIS = 2000;
    private static final long TYPING_ENTRY_MAX_AGE_MILLIS = 60_000;
    private static final int TYPING_PRUNE_THRESHOLD = 1000;

    private final DirectMessageConversationJpaRepository conversationRepository;
    private final DirectMessageJpaRepository messageRepository;
    private final DirectMessageReadStateJpaRepository readStateRepository;
    private final SimpMessagingTemplate messagingTemplate;
    private final PushNotificationService pushNotificationService;
    private final MessageReactionService reactionService;

    // Not final, so @RequiredArgsConstructor leaves it out; tests swap it to control time.
    private Clock clock = Clock.systemUTC();
    /** "conversationId:personId" -> millis of the last typing signal let through. In memory only. */
    private final ConcurrentHashMap<String, Long> lastTypingSignal = new ConcurrentHashMap<>();

    void setClock(Clock clock) {
        this.clock = clock;
    }

    /** What one other participant has read; the nulls mean they haven't read anything yet. */
    public record ReadMarker(String uid, String name, Long lastReadMessageId, String readAt) {
    }

    public record UnreadSender(String uid, String name) {
    }

    /**
     * {@code people} is every distinct person with at least one unread message for
     * the viewer (the notification badge counts people, not messages), most recent
     * first; {@code unreadByConversation} is the unread message count per conversation.
     */
    public record UnreadSummary(List<UnreadSender> people, Map<Long, Long> unreadByConversation) {
    }

    /**
     * One message a search found. {@code excerpt} is plain text around the match, never
     * HTML, so the page can show it without sanitising it.
     */
    public record SearchHit(Long id, Long conversationId, String senderUid, String senderName,
            String sentAt, String excerpt) {
    }

    /**
     * Finds or creates the conversation between {@code requester} and
     * {@code others}. A 1:1 conversation (exactly one other person) is reused
     * the next time either person starts a chat with the other; a group of 3+
     * people always gets a brand-new conversation, since there's no single
     * "the" conversation for an arbitrary group of participants -- this
     * matches how Groups already has no dedup for its member lists.
     */
    @Transactional
    public DirectMessageConversation getOrCreateConversation(Person requester, List<Person> others) {
        if (requester == null) {
            throw new IllegalArgumentException("requester is required");
        }
        if (others == null || others.isEmpty()) {
            throw new IllegalArgumentException("at least one other participant is required");
        }

        List<Person> dedupedOthers = dedupeParticipants(others, requester);
        if (dedupedOthers.size() == 1) {
            Person other = dedupedOthers.get(0);
            List<DirectMessageConversation> existing = conversationRepository.findByParticipantsContaining(requester);
            for (DirectMessageConversation conversation : existing) {
                List<Person> participants = conversation.getParticipants();
                if (participants.size() == 2 && containsPerson(participants, other)) {
                    return conversation;
                }
            }
        }

        List<Person> participants = new ArrayList<>();
        participants.add(requester);
        participants.addAll(dedupedOthers);

        return conversationRepository.save(new DirectMessageConversation(participants));
    }

    /**
     * The security boundary: only participants may read or post in a
     * conversation. Compared by id rather than Person.equals(), since equals()
     * on JPA entities can be unreliable across separately-loaded instances.
     */
    public boolean isParticipant(DirectMessageConversation conversation, Person person) {
        return containsPerson(conversation.getParticipants(), person);
    }

    @Transactional(readOnly = true)
    public List<DirectMessage> getMessages(DirectMessageConversation conversation) {
        return messageRepository.findByConversationOrderBySentAtAsc(conversation);
    }

    @Transactional
    public DirectMessageEvent postMessage(DirectMessageConversation conversation, Person sender, String body) {
        return postMessage(conversation, sender, body, null);
    }

    /** {@code image} is an optional data URL; a message may be an image with no text. */
    @Transactional
    public DirectMessageEvent postMessage(DirectMessageConversation conversation, Person sender,
            String body, String image) {
        String text = body == null ? "" : body.trim();
        // Only a text-only message has to have text in it.
        if (image == null || image.isBlank()) {
            validateMessageBody(body);
        } else if (text.length() > MAX_BODY_LENGTH) {
            throw new IllegalArgumentException("body is too long");
        }
        if (CallRecord.isIn(text)) {
            throw new IllegalArgumentException("A message can't hold a call's record");
        }
        DirectMessageEvent event = save(conversation, sender, text, image);

        // Posting in a conversation means the sender has caught up on it.
        advanceReadMarker(conversation, sender, event.getId());
        // And that they stopped typing: pages drop the sender's "typing" when the message arrives, so the
        // throttle forgets them too, and typing the next message shows at once.
        lastTypingSignal.remove(typingKey(conversation, sender));

        messagingTemplate.convertAndSend(DM_TOPIC_PREFIX + conversation.getId(), event);
        notifyOthers(conversation, sender, body);
        return event;
    }

    /**
     * A call's start or end, which Spring writes into the conversation for the person who started
     * the call (CallRecords): saved and sent like a message, but it doesn't mark the conversation
     * read for them, and only a call's start (notify) goes to the others' phones.
     */
    @Transactional
    public DirectMessageEvent postRecord(Long conversationId, Person author, String record, boolean notify) {
        DirectMessageConversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new NoSuchElementException("Conversation not found"));
        validateMessageBody(record);
        DirectMessageEvent event = save(conversation, author, record.trim(), null);
        messagingTemplate.convertAndSend(DM_TOPIC_PREFIX + conversation.getId(), event);
        if (notify) {
            notifyOthers(conversation, author, record);
        }
        return event;
    }

    // Saves the message, and returns the frame that tells the conversation's topic about it.
    private DirectMessageEvent save(DirectMessageConversation conversation, Person sender, String text, String image) {
        DirectMessage message = messageRepository.save(
                new DirectMessage(conversation, sender, text, image));

        return DirectMessageEvent.builder()
                .id(message.getId())
                .conversationId(conversation.getId())
                .type("message")
                .senderUid(sender.getUid())
                .senderName(sender.getName())
                .senderPfp(sender.getPfp())
                .body(text)
                .image(image)
                .sentAt(message.getSentAt().toString())
                .build();
    }

    // Everyone else in the conversation gets a phone notification once this commits.
    // The socket topic only reaches tabs that are open; push reaches a locked phone.
    // Tapping it opens the conversation; one tag per conversation so a burst of
    // messages collapses into the newest instead of stacking up.
    private void notifyOthers(DirectMessageConversation conversation, Person sender, String body) {
        String url = "/dm?dm=" + conversation.getId();
        String tag = "dm-" + conversation.getId();
        for (Person participant : conversation.getParticipants()) {
            if (!participant.getId().equals(sender.getId())) {
                pushNotificationService.notifyPerson(participant, sender.getName(), body, url, tag);
            }
        }
    }

    /**
     * Only the original sender may edit, and only while the message hasn't been deleted. A call's
     * record (CallRecord) can't be edited, and an edit can't add one.
     * Throws {@link NoSuchElementException} if {@code messageId} isn't in this conversation,
     * {@link SecurityException} if {@code requester} didn't send it or it is a call's record,
     * {@link IllegalArgumentException} if the new body holds a call's record.
     *
     * {@code noRollbackFor}: these are expected, caller-handled outcomes (404/403/409), not
     * failures -- without it, the exception crossing this method's transactional boundary
     * marks the (shared, REQUIRED-propagation) transaction rollback-only, and the controller's
     * own @Transactional then fails to commit with UnexpectedRollbackException even though it
     * catches the exception and returns a normal response.
     */
    @Transactional(noRollbackFor = {NoSuchElementException.class, SecurityException.class, IllegalStateException.class,
            IllegalArgumentException.class})
    public DirectMessage editMessage(
            DirectMessageConversation conversation, Person requester, Long messageId, String newBody) {
        if (CallRecord.isIn(newBody)) {
            throw new IllegalArgumentException("A message can't hold a call's record");
        }
        DirectMessage message = messageRepository.findByIdAndConversation(messageId, conversation)
                .orElseThrow(() -> new NoSuchElementException("Message not found"));
        if (!message.getSender().getId().equals(requester.getId())) {
            throw new SecurityException("Not the message sender");
        }
        if (CallRecord.isRecord(message.getBody())) {
            throw new SecurityException("A call's record can't be changed");
        }
        if (message.isDeleted()) {
            throw new IllegalStateException("Message was deleted");
        }

        message.setBody(newBody);
        message.setEdited(true);
        messageRepository.save(message);

        DirectMessageEvent event = DirectMessageEvent.builder()
                .id(message.getId())
                .conversationId(conversation.getId())
                .senderUid(requester.getUid())
                .senderName(requester.getName())
                .body(newBody)
                .sentAt(message.getSentAt().toString())
                .type("edited")
                .edited(true)
                .build();
        messagingTemplate.convertAndSend(DM_TOPIC_PREFIX + conversation.getId(), event);
        return message;
    }

    /**
     * Soft-delete: the row stays (so the conversation's order and read-state markers aren't
     * disturbed) but its body is cleared and {@code deleted} is set, so history shows a
     * tombstone instead of just dropping the message. Same ownership rule as {@link #editMessage},
     * a call's record can't be deleted either, and the same {@code noRollbackFor} reasoning -- see
     * the comment there.
     */
    @Transactional(noRollbackFor = {NoSuchElementException.class, SecurityException.class})
    public void deleteMessage(DirectMessageConversation conversation, Person requester, Long messageId) {
        DirectMessage message = messageRepository.findByIdAndConversation(messageId, conversation)
                .orElseThrow(() -> new NoSuchElementException("Message not found"));
        if (!message.getSender().getId().equals(requester.getId())) {
            throw new SecurityException("Not the message sender");
        }
        if (CallRecord.isRecord(message.getBody())) {
            throw new SecurityException("A call's record can't be deleted");
        }
        if (message.isDeleted()) {
            return;
        }

        message.setDeleted(true);
        message.setBody("");
        messageRepository.save(message);
        // A tombstone shows no reactions, so none are kept for it. They're removed after the delete
        // commits: an error from the reactions table inside this transaction would undo the delete.
        Long conversationId = conversation.getId();
        afterCommit(() -> removeReactions(conversationId, messageId));

        DirectMessageEvent event = DirectMessageEvent.builder()
                .id(message.getId())
                .conversationId(conversation.getId())
                .senderUid(requester.getUid())
                .senderName(requester.getName())
                .sentAt(message.getSentAt().toString())
                .type("deleted")
                .deleted(true)
                .build();
        messagingTemplate.convertAndSend(DM_TOPIC_PREFIX + conversation.getId(), event);
    }

    /**
     * Adds ({@code on}) or removes {@code person}'s reaction to a message, then tells the
     * conversation's topic with a "reactions" frame. A reaction isn't a message: nobody gets a
     * phone notification and nothing becomes unread. Throws {@link NoSuchElementException} if
     * the message isn't in this conversation and {@link IllegalStateException} if it was
     * deleted; {@code noRollbackFor} for the reason given on {@link #editMessage}.
     */
    @Transactional(noRollbackFor = {NoSuchElementException.class, IllegalStateException.class})
    public List<MessageReactionService.ReactionSummary> setReaction(DirectMessageConversation conversation,
            Person person, Long messageId, Reaction reaction, boolean on) {
        DirectMessage message = messageRepository.findByIdAndConversation(messageId, conversation)
                .orElseThrow(() -> new NoSuchElementException("Message not found"));
        if (message.isDeleted()) {
            throw new IllegalStateException("Message was deleted");
        }

        String key = String.valueOf(messageId);
        if (on) {
            reactionService.add(ChatType.DM, conversation.getId(), key, person, reaction);
        } else {
            reactionService.remove(ChatType.DM, conversation.getId(), key, person, reaction);
        }
        List<MessageReactionService.ReactionSummary> reactions =
                reactionService.forMessage(ChatType.DM, conversation.getId(), key);

        // The frame goes out once this commits, with the reactions read again then. Read here,
        // inside this transaction, they could miss a reaction someone else saved at the same time,
        // and that person's frame would miss this one.
        Long conversationId = conversation.getId();
        afterCommit(() -> messagingTemplate.convertAndSend(DM_TOPIC_PREFIX + conversationId, DirectMessageEvent.builder()
                .id(messageId)
                .conversationId(conversationId)
                .type("reactions")
                .reactions(reactionService.forMessageNow(ChatType.DM, conversationId, key))
                .build()));
        return reactions;
    }

    // Runs once the current transaction commits, or right away outside one.
    /** Removes a deleted message's reactions. The delete is already done, so a failure is only logged. */
    private void removeReactions(Long conversationId, Long messageId) {
        try {
            reactionService.removeAllFor(ChatType.DM, conversationId, String.valueOf(messageId));
        } catch (DataAccessException e) {
            log.warn("Could not remove the reactions of deleted message {} in conversation {}",
                    messageId, conversationId, e);
        }
    }

    private static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    @Transactional(readOnly = true)
    public UnreadSummary getUnreadSummary(Person person) {
        Map<String, UnreadSender> people = new LinkedHashMap<>();
        Map<Long, Long> unreadByConversation = new LinkedHashMap<>();
        for (UnreadMessageCount row : messageRepository.countUnreadBySender(person)) {
            people.putIfAbsent(row.senderUid(), new UnreadSender(row.senderUid(), row.senderName()));
            unreadByConversation.merge(row.conversationId(), row.unreadCount(), Long::sum);
        }
        return new UnreadSummary(List.copyOf(people.values()), unreadByConversation);
    }

    /**
     * Messages in {@code person}'s own conversations whose text contains {@code query},
     * newest first, at most {@link #MAX_SEARCH_RESULTS}. Case is ignored.
     *
     * The database filters on the stored HTML, which also matches tag and class names
     * (a search for "strong" finds every bold message), so each candidate's plain text
     * is checked again here. Throws {@link IllegalArgumentException} for a query that is
     * too short or too long; {@code noRollbackFor} for the reason given on
     * {@link #editMessage}.
     */
    @Transactional(readOnly = true, noRollbackFor = IllegalArgumentException.class)
    public List<SearchHit> searchMessages(Person person, String query) {
        return searchMessages(person, query, null);
    }

    /**
     * Same as {@link #searchMessages(Person, String)}, limited to one conversation when
     * {@code conversationId} is given. A conversation the person isn't in finds nothing.
     */
    @Transactional(readOnly = true, noRollbackFor = IllegalArgumentException.class)
    public List<SearchHit> searchMessages(Person person, String query, Long conversationId) {
        String term = query == null ? "" : query.trim();
        if (term.length() < MIN_SEARCH_LENGTH) {
            throw new IllegalArgumentException("query needs at least " + MIN_SEARCH_LENGTH + " characters");
        }
        if (term.length() > MAX_SEARCH_LENGTH) {
            throw new IllegalArgumentException("query is too long");
        }

        String pattern = DirectMessageSearchText.likePattern(term);
        PageRequest page = PageRequest.of(0, SEARCH_CANDIDATE_LIMIT);
        List<DirectMessage> candidates = conversationId == null
                ? messageRepository.findSearchCandidates(person, pattern, page)
                : messageRepository.findSearchCandidatesInConversation(person, conversationId, pattern, page);

        List<SearchHit> hits = new ArrayList<>();
        for (DirectMessage message : candidates) {
            String excerpt = DirectMessageSearchText.excerpt(
                    DirectMessageSearchText.plainText(message.getBody()), term);
            if (excerpt.isEmpty()) {
                continue; // matched only inside the HTML markup
            }
            hits.add(new SearchHit(
                    message.getId(),
                    message.getConversation().getId(),
                    message.getSender().getUid(),
                    message.getSender().getName(),
                    message.getSentAt().toString(),
                    excerpt));
            if (hits.size() == MAX_SEARCH_RESULTS) {
                break;
            }
        }
        return hits;
    }

    /** Marks everything currently in the conversation as read for {@code person}. */
    @Transactional
    public void markRead(DirectMessageConversation conversation, Person person) {
        messageRepository.findTopByConversationOrderByIdDesc(conversation)
                .ifPresent(latest -> advanceReadMarker(conversation, person, latest.getId()));
    }

    private void advanceReadMarker(DirectMessageConversation conversation, Person person, Long messageId) {
        DirectMessageReadState state = readStateRepository.findByConversationAndPerson(conversation, person)
                .orElseGet(() -> new DirectMessageReadState(conversation, person));
        if (state.getLastReadMessageId() == null || state.getLastReadMessageId() < messageId) {
            Instant readAt = clock.instant();
            state.setLastReadMessageId(messageId);
            state.setLastReadAt(readAt);
            readStateRepository.save(state);
            // Only a marker that moved is news; re-reading the same message tells nobody anything.
            // It goes out once saved, so nobody sees "Seen" for a read that rolled back.
            DirectMessageStatusEvent event = DirectMessageStatusEvent.read(
                    conversation.getId(), person.getUid(), person.getName(), messageId, readAt.toString());
            afterCommit(() -> broadcastStatus(conversation, event));
        }
    }

    /**
     * Tells the others in the conversation that {@code person} is typing. Nothing is stored;
     * a person's signals are let through at most once per {@link #TYPING_THROTTLE_MILLIS}
     * per conversation. Returns whether this one was broadcast.
     */
    public boolean typing(DirectMessageConversation conversation, Person person) {
        long now = clock.millis();
        boolean[] allowed = {false};
        lastTypingSignal.compute(typingKey(conversation, person), (key, last) -> {
            if (last == null || now - last >= TYPING_THROTTLE_MILLIS) {
                allowed[0] = true;
                return now;
            }
            return last;
        });
        if (!allowed[0]) {
            return false;
        }
        pruneTypingSignals(now);
        broadcastStatus(conversation, DirectMessageStatusEvent.typing(
                conversation.getId(), person.getUid(), person.getName()));
        return true;
    }

    /**
     * Tells the others that {@code person} stopped typing: cleared the box or went idle. Only a typing signal
     * that went out has a stop to send, so a stop with nothing before it is dropped. It forgets that signal,
     * so typing again shows at once. Returns whether this one was broadcast.
     */
    public boolean stoppedTyping(DirectMessageConversation conversation, Person person) {
        if (lastTypingSignal.remove(typingKey(conversation, person)) == null) {
            return false;
        }
        broadcastStatus(conversation, DirectMessageStatusEvent.stoppedTyping(
                conversation.getId(), person.getUid(), person.getName()));
        return true;
    }

    private static String typingKey(DirectMessageConversation conversation, Person person) {
        return conversation.getId() + ":" + person.getId();
    }

    /** Keeps the throttle map from growing forever: drops stale entries once it is large. */
    private void pruneTypingSignals(long now) {
        if (lastTypingSignal.size() > TYPING_PRUNE_THRESHOLD) {
            lastTypingSignal.values().removeIf(last -> now - last > TYPING_ENTRY_MAX_AGE_MILLIS);
        }
    }

    /** What everyone except {@code viewer} has read in the conversation. */
    @Transactional(readOnly = true)
    public List<ReadMarker> readMarkers(DirectMessageConversation conversation, Person viewer) {
        Map<Long, DirectMessageReadState> statesByPerson = new LinkedHashMap<>();
        for (DirectMessageReadState state : readStateRepository.findByConversation(conversation)) {
            statesByPerson.put(state.getPerson().getId(), state);
        }
        List<ReadMarker> markers = new ArrayList<>();
        for (Person participant : conversation.getParticipants()) {
            if (participant.getId().equals(viewer.getId())) {
                continue;
            }
            DirectMessageReadState state = statesByPerson.get(participant.getId());
            markers.add(new ReadMarker(
                    participant.getUid(),
                    participant.getName(),
                    state == null ? null : state.getLastReadMessageId(),
                    state == null || state.getLastReadAt() == null ? null : state.getLastReadAt().toString()));
        }
        return markers;
    }

    private void broadcastStatus(DirectMessageConversation conversation, DirectMessageStatusEvent event) {
        messagingTemplate.convertAndSend(DM_TOPIC_PREFIX + conversation.getId() + STATUS_TOPIC_SUFFIX, event);
    }

    private boolean containsPerson(List<Person> people, Person target) {
        return people.stream().anyMatch(person -> person.getId().equals(target.getId()));
    }

    private void validateMessageBody(String body) {
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("body is required");
        }
        if (body.trim().length() > MAX_BODY_LENGTH) {
            throw new IllegalArgumentException("body is too long");
        }
    }

    private List<Person> dedupeParticipants(List<Person> others, Person requester) {
        Set<Long> seenIds = new LinkedHashSet<>();
        List<Person> deduped = new ArrayList<>();
        for (Person person : others) {
            if (person == null || person.getId() == null || person.getId().equals(requester.getId())) {
                continue;
            }
            if (seenIds.add(person.getId())) {
                deduped.add(person);
            }
        }
        return deduped;
    }
}
