package com.corpusai.chat;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
public class ChatMemoryStoreImpl implements ChatMemoryStore {

    private final ChatMessageRepository chatMessageRepository;

    // The system prompt has to round-trip through this store even though it is not part of the
    // persisted transcript. AiServices builds the entire outbound request from chatMemory.messages(),
    // and MessageWindowChatMemory holds no state of its own - it re-reads this store on every call.
    // So a SystemMessage that is merely dropped on write never reaches the model at all, taking the
    // language lock and the grounding rule with it. Kept off to the side rather than in chat_messages
    // so the transcript stays a clean USER/ASSISTANT record.
    //
    // Transient by design: ChatService rebuilds the prompt from the subject and the session language
    // on every request and re-adds it before the first read, so an empty slot costs nothing and a
    // stale one cannot outlive an admin's edit to the subject prompt. Same 1-hour idle window as the
    // ChatMemoryRegistry cache holding the memories themselves.
    private final Cache<UUID, SystemMessage> systemPrompts = Caffeine.newBuilder()
            .expireAfterAccess(1, TimeUnit.HOURS)
            .build();

    public ChatMemoryStoreImpl(ChatMessageRepository chatMessageRepository) {
        this.chatMessageRepository = chatMessageRepository;
    }

    // The system prompt leads, which is also what MessageWindowChatMemory assumes: its eviction skips
    // index 0 when a SystemMessage sits there, so the prompt survives a full window.
    @Override
    public List<ChatMessage> getMessages(Object memoryId) {
        UUID sessionId = (UUID) memoryId;
        List<ChatMessage> messages = new ArrayList<>();

        SystemMessage systemPrompt = systemPrompts.getIfPresent(sessionId);
        if (systemPrompt != null) {
            messages.add(systemPrompt);
        }
        chatMessageRepository.findAllBySessionIdOrderByCreatedAtAsc(sessionId).stream()
                .map(this::toLangChainMessage)
                .forEach(messages::add);

        return messages;
    }

    // MessageWindowChatMemory.add() always passes the full sliding window here, not just
    // the new message - persisting that verbatim would silently drop history beyond the
    // window and break the "full transcript" history endpoint. Eviction only ever trims
    // from the front, so the last element is always exactly the message just added;
    // appending only that keeps chat_messages a complete, append-only transcript.
    @Override
    public void updateMessages(Object memoryId, List<ChatMessage> messages) {
        if (messages.isEmpty()) {
            return;
        }
        UUID sessionId = (UUID) memoryId;
        ChatMessage last = messages.get(messages.size() - 1);
        if (last instanceof UserMessage userMessage) {
            chatMessageRepository.save(new com.corpusai.chat.ChatMessage(sessionId, MessageRole.USER, userMessage.singleText()));
        } else if (last instanceof AiMessage aiMessage) {
            chatMessageRepository.save(new com.corpusai.chat.ChatMessage(sessionId, MessageRole.ASSISTANT, aiMessage.text()));
        } else if (last instanceof SystemMessage systemMessage) {
            // Kept out of the transcript but held for the next read - see systemPrompts. Replacing
            // unconditionally is what lets an edited subject prompt take effect on the next request:
            // MessageWindowChatMemory drops the superseded one and appends the new one last.
            systemPrompts.put(sessionId, systemMessage);
        }
    }

    @Override
    public void deleteMessages(Object memoryId) {
        UUID sessionId = (UUID) memoryId;
        systemPrompts.invalidate(sessionId);
        chatMessageRepository.deleteAll(chatMessageRepository.findAllBySessionIdOrderByCreatedAtAsc(sessionId));
    }

    private ChatMessage toLangChainMessage(com.corpusai.chat.ChatMessage message) {
        return message.getRole() == MessageRole.USER
                ? UserMessage.from(message.getContent())
                : AiMessage.from(message.getContent());
    }
}
