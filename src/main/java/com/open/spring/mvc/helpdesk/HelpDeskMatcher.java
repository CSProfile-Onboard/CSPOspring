package com.open.spring.mvc.helpdesk;

import java.util.List;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.open.spring.mvc.directmessages.DirectMessageConversation;
import com.open.spring.mvc.directmessages.DirectMessageConversationJpaRepository;
import com.open.spring.mvc.directmessages.DirectMessageService;
import com.open.spring.mvc.groups.MentorRules;
import com.open.spring.mvc.helpdesk.HelpDeskViews.RequestView;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

import lombok.extern.slf4j.Slf4j;

/**
 * Volunteering: matches a helper with an open request and opens their private conversation in Messages.
 *
 * Three steps, each in its own transaction: claim the request (HelpDeskService.claim, which the entity's version
 * keeps to one volunteer), find or open the direct message between the two (DirectMessageService), then send the
 * helper's first message there, which notifies the requester the way any direct message does (the navbar bell
 * and a push to their phone). A new conversation is never queried in the transaction that saved it (see
 * DirectMessageApiController.startConversation), so the message is sent from a fresh load of it.
 *
 * If the conversation can't be opened, the claim is undone and the request is open again. Direct messages follow
 * the mentor rules, so a match that would include a mentor is refused before anything changes.
 */
@Slf4j
@Service
public class HelpDeskMatcher {

    /** A mentor rule refused the match: the controller answers with the refusal's 403 and reason. */
    public static class RefusedException extends RuntimeException {
        private final MentorRules.Refusal refusal;

        RefusedException(MentorRules.Refusal refusal) {
            super(refusal.name());
            this.refusal = refusal;
        }

        public MentorRules.Refusal refusal() {
            return refusal;
        }
    }

    private final HelpDeskService helpDesk;
    private final DirectMessageService directMessages;
    private final DirectMessageConversationJpaRepository conversations;
    private final PersonJpaRepository people;
    private final TransactionTemplate transactions;

    public HelpDeskMatcher(HelpDeskService helpDesk, DirectMessageService directMessages,
            DirectMessageConversationJpaRepository conversations, PersonJpaRepository people,
            PlatformTransactionManager transactionManager) {
        this.helpDesk = helpDesk;
        this.directMessages = directMessages;
        this.conversations = conversations;
        this.people = people;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    /** Makes {@code helper} the helper of request {@code id} and opens their conversation. */
    public RequestView volunteer(Person helper, String id) {
        HelpRequestEntity request = helpDesk.find(id);
        Person requester = people.findByUid(request.getRequesterUid());
        if (requester == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The student who asked no longer has an account.");
        }
        Optional<MentorRules.Refusal> refusal = MentorRules.shareDirectMessages(List.of(requester, helper));
        if (refusal.isPresent()) {
            throw new RefusedException(refusal.get());
        }

        HelpRequestEntity claimed = helpDesk.claim(helper, id);
        try {
            DirectMessageConversation conversation = directMessages.getOrCreateConversation(helper, List.of(requester));
            Long conversationId = conversation.getId();
            helpDesk.attachConversation(id, conversationId);
            String intro = HelpDeskRules.introMessage(claimed.getLessonTitle(), claimed.getPart(),
                    claimed.getDescription());
            transactions.executeWithoutResult(status -> directMessages.postMessage(
                    conversations.findById(conversationId).orElseThrow(), people.findByUid(helper.getUid()), intro));
        } catch (RuntimeException failure) {
            log.warn("Help Desk: could not open the conversation for request {}: {}", id, failure.getMessage());
            helpDesk.unclaim(id, helper.getUid());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Could not open a conversation with them just now. Try again.");
        }
        return helpDesk.view(helper, id);
    }
}
