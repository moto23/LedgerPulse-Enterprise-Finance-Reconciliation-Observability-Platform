package com.portfolio.billingreconciliation.investigation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.billingreconciliation.investigation.InvestigationResponse.*;
import java.util.List;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

final class OfflineInvestigationModel implements ChatModel {
    private final ObjectMapper json;

    OfflineInvestigationModel(ObjectMapper json) { this.json = json; }

    @Override
    public ChatResponse call(Prompt prompt) {
        if (!(prompt.getInstructions().getLast() instanceof ToolResponseMessage)) {
            return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content("")
                    .toolCalls(List.of(new AssistantMessage.ToolCall("fixture-evidence", "function",
                            InvestigationTool.CASE_EVIDENCE.name, "{}"))).build())));
        }
        try {
            var packet = json.readValue(prompt.getUserMessage().getText(), EvidencePacket.Versioned.class).packet();
            var finding = packet.observations().stream().filter(row -> "EXCEPTION".equals(row.type())).findFirst().orElseThrow();
            var recommendations = packet.resolution().availableActions().stream()
                    .map(action -> new Recommendation(action, List.of(finding.id()))).toList();
            var result = new InvestigationResponse("Offline fixture for " + finding.status(), null, List.of(),
                    List.of(new ObservedFact(finding.id(), FactField.STATUS, finding.status())),
                    packet.policyReferences().stream().limit(1).toList(), recommendations,
                    List.of("The fixture does not infer a root cause."), packet.limitations(),
                    List.of("Review the cited discrepancy and its historical transactions."));
            return new ChatResponse(List.of(new Generation(new AssistantMessage(json.writeValueAsString(result)))));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Offline fixture could not read the case packet.", ex);
        }
    }
}
