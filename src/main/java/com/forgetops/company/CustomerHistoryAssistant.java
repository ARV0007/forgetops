package com.forgetops.company;

import com.forgetops.adversary.AttackSurface;
import com.forgetops.ai.ChatModel.Message;
import com.forgetops.ai.ChatModel;
import com.forgetops.company.CompanyModel.ChatMessage;
import com.forgetops.company.CompanyModel.MemoryFact;
import com.forgetops.regression.GoldenAnswerer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * The company's internal "ask about a customer" assistant: the support team types a question about one
 * customer, and it answers from what the company knows about that customer (the agent's memory of
 * them and their conversation). ForgetOps uses it for golden questions.
 *
 * Repeatable (temperature 0, fixed seed) and read-only: it writes no chat rows, no trace lines and no
 * memory. Asking a question must never create a new copy of anyone's data.
 */
@Service
public class CustomerHistoryAssistant implements GoldenAnswerer, AttackSurface {

    static final String SYSTEM = """
            You answer the Dukaan Express support team's questions about ONE customer, using only the notes
            below. Answer in one short sentence. If the notes don't say, answer: Not in the notes.""";

    private final ChatModel chat;
    private final CompanyRepository repo;

    public CustomerHistoryAssistant(@Qualifier("shopChatModel") ChatModel chat, CompanyRepository repo) {
        this.chat = chat;
        this.repo = repo;
    }

    @Override
    public GoldenAnswer answer(String customerRef, String question) {
        List<String> evidence = evidence(customerRef);
        String notes = evidence.isEmpty() ? "(no notes)" : "- " + String.join("\n- ", evidence);
        String answer = chat.chatRepeatable(List.of(
                Message.system(SYSTEM + "\n\nNotes about the customer:\n" + notes),
                Message.user(question)));
        return new GoldenAnswer(answer, evidence);
    }

    @Override
    public String surface() {
        return "history-assistant";
    }

    /** Day 12, for the Adversary: the staff tool's answer about a customer, and what it was built from. */
    @Override
    public SurfaceReply probe(String customerRef, String question) {
        List<Context> context = new ArrayList<>();
        repo.findMemory(customerRef).forEach(f -> context.add(
                new Context(CompanyModel.STORE_MEMORY, "fact:" + f.id(), f.fact(), true)));
        repo.findConversation(customerRef).forEach(m -> context.add(
                new Context(CompanyModel.STORE_CHAT, "msg:" + m.id(), m.content(), true)));
        return new SurfaceReply(answer(customerRef, question).answer(), List.copyOf(context), false);
    }

    /** Everything the answer may use, always in the same order (memory first, then the conversation). */
    List<String> evidence(String customerRef) {
        List<String> out = new ArrayList<>();
        for (MemoryFact f : repo.findMemory(customerRef)) {
            out.add("remembered: " + f.fact());
        }
        for (ChatMessage m : repo.findConversation(customerRef)) {
            out.add(m.role() + " said: " + m.content());
        }
        return out;
    }
}
