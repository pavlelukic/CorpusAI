
package com.corpusai.chat;

import com.corpusai.auth.Role;
import com.corpusai.auth.User;
import com.corpusai.auth.UserRepository;
import com.corpusai.model.ModelProvider;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
class ChatMemoryStoreImplTest {

    @Autowired
    private ChatMemoryStoreImpl chatMemoryStore;

    @Autowired
    private ChatSessionRepository chatSessionRepository;

    @Autowired
    private ChatMessageRepository chatMessageRepository;

    @Autowired
    private UserRepository userRepository;

    private ChatSession createSession() {
        User user = userRepository.save(new User("student@example.com", "hash", "Student", Role.USER));
        return chatSessionRepository.save(
                new ChatSession(user.getId(), "softverski-proces", "sr", ModelProvider.OPENAI));
    }

    @Test
    void newSessionHasNoMessages() {
        ChatSession session = createSession();

        assertThat(chatMemoryStore.getMessages(session.getId())).isEmpty();
    }

    @Test
    void updateMessagesAppendsOnlyTheNewlyAddedMessage() {
        ChatSession session = createSession();

        chatMemoryStore.updateMessages(session.getId(), List.of(UserMessage.from("What is a design pattern?")));
        chatMemoryStore.updateMessages(session.getId(), List.of(
                UserMessage.from("What is a design pattern?"),
                AiMessage.from("A design pattern is a reusable solution to a recurring problem.")));

        List<ChatMessage> messages = chatMemoryStore.getMessages(session.getId());

        assertThat(messages).hasSize(2);
        assertThat(messages.get(0)).isInstanceOf(UserMessage.class);
        assertThat(((UserMessage) messages.get(0)).singleText()).isEqualTo("What is a design pattern?");
        assertThat(messages.get(1)).isInstanceOf(AiMessage.class);
        assertThat(((AiMessage) messages.get(1)).text())
                .isEqualTo("A design pattern is a reusable solution to a recurring problem.");
    }

    @Test
    void systemMessagesAreHeldForRecallButKeptOutOfTheTranscript() {
        ChatSession session = createSession();
        SystemMessage systemPrompt = SystemMessage.from("You are a tutor.");

        chatMemoryStore.updateMessages(session.getId(), List.of(systemPrompt));

        // Recalled, so it reaches the model on the next request...
        assertThat(chatMemoryStore.getMessages(session.getId())).containsExactly(systemPrompt);
        // ...but never written to chat_messages, which stays a USER/ASSISTANT record.
        assertThat(chatMessageRepository.findAllBySessionIdOrderByCreatedAtAsc(session.getId())).isEmpty();
    }

    @Test
    void systemPromptLeadsTheRecalledWindow() {
        ChatSession session = createSession();
        SystemMessage systemPrompt = SystemMessage.from("You are a tutor.");

        chatMemoryStore.updateMessages(session.getId(), List.of(systemPrompt));
        chatMemoryStore.updateMessages(session.getId(), List.of(UserMessage.from("What is a design pattern?")));

        // MessageWindowChatMemory's eviction only skips index 0 when a SystemMessage sits there,
        // so the prompt has to come back first or it is the first thing dropped from a full window.
        assertThat(chatMemoryStore.getMessages(session.getId()))
                .element(0)
                .isEqualTo(systemPrompt);
    }

    // The regression test for the bug this store shipped with: it dropped SystemMessages on write
    // and never returned them, and since AiServices builds the whole request out of
    // chatMemory.messages(), every chat call went to the model with no system prompt at all - no
    // language lock, no "answer only from context". Asserting on the store alone cannot catch that;
    // the invariant only shows up once MessageWindowChatMemory is composed over it, as in production.
    @Test
    void systemPromptSurvivesTheRoundTripThroughChatMemory() {
        ChatSession session = createSession();
        ChatMemory memory = memoryOver(session);
        SystemMessage systemPrompt = SystemMessage.from("Always respond in Serbian. Answer only from the context.");

        // The order DefaultAiServices uses on every request.
        memory.add(systemPrompt);
        memory.add(UserMessage.from("Ko je bio Napoleon?"));

        assertThat(memory.messages()).first().isEqualTo(systemPrompt);
    }

    @Test
    void systemPromptIsNotDuplicatedAcrossTurns() {
        ChatSession session = createSession();
        ChatMemory memory = memoryOver(session);
        SystemMessage systemPrompt = SystemMessage.from("You are a tutor.");

        memory.add(systemPrompt);
        memory.add(UserMessage.from("First question?"));
        memory.add(AiMessage.from("First answer."));
        memory.add(systemPrompt);
        memory.add(UserMessage.from("Second question?"));

        assertThat(memory.messages()).filteredOn(SystemMessage.class::isInstance).hasSize(1);
    }

    @Test
    void editedSystemPromptReplacesThePreviousOne() {
        ChatSession session = createSession();
        ChatMemory memory = memoryOver(session);
        SystemMessage edited = SystemMessage.from("Always respond in English.");

        memory.add(SystemMessage.from("Always respond in Serbian."));
        memory.add(UserMessage.from("A question?"));
        memory.add(edited);

        assertThat(memory.messages()).filteredOn(SystemMessage.class::isInstance).containsExactly(edited);
    }

    private ChatMemory memoryOver(ChatSession session) {
        return MessageWindowChatMemory.builder()
                .id(session.getId())
                .maxMessages(21)
                .chatMemoryStore(chatMemoryStore)
                .build();
    }

    @Test
    void deleteMessagesRemovesAllRowsForSession() {
        ChatSession session = createSession();
        chatMemoryStore.updateMessages(session.getId(), List.of(UserMessage.from("hi")));

        chatMemoryStore.deleteMessages(session.getId());

        assertThat(chatMemoryStore.getMessages(session.getId())).isEmpty();
    }
}
