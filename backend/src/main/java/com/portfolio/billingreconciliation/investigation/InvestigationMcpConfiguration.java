package com.portfolio.billingreconciliation.investigation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.billingreconciliation.security.InvestigationTools;
import com.portfolio.billingreconciliation.service.ResourceNotFoundException;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.transport.WebMvcStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.concurrent.DelegatingSecurityContextCallable;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.investigation-ai.mcp-enabled", havingValue = "true")
class InvestigationMcpConfiguration {
    @Bean
    WebMvcStatelessServerTransport investigationMcpTransport() {
        return WebMvcStatelessServerTransport.builder().messageEndpoint("/api/cases/{caseId}/mcp")
                .contextExtractor(request -> McpTransportContext.create(Map.of(
                        "caseId", request.pathVariable("caseId"), "security", SecurityContextHolder.getContext())))
                .build();
    }

    @Bean
    McpStatelessSyncServer investigationMcpServer(WebMvcStatelessServerTransport transport, InvestigationTools tools,
            ObjectMapper json) {
        var server = McpServer.sync(transport).serverInfo("LedgerPulse Investigation", "1.0")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build());
        for (var tool : InvestigationTool.values()) {
            var definition = McpSchema.Tool.builder().name(tool.name).description(tool.description)
                    .inputSchema(io.modelcontextprotocol.json.McpJsonDefaults.getMapper(), InvestigationTool.NO_ARGUMENTS).build();
            server.toolCall(definition, (context, request) -> {
                if (request.arguments() != null && !request.arguments().isEmpty()) return toolError("INVALID_TOOL_ARGUMENTS");
                try {
                    var caseId = UUID.fromString((String) context.get("caseId"));
                    var scoped = new DelegatingSecurityContextCallable<>(
                            () -> tool.read.apply(tools, caseId), (SecurityContext) context.get("security"));
                    return McpSchema.CallToolResult.builder().addTextContent(json.writeValueAsString(scoped.call())).build();
                } catch (ResourceNotFoundException | AccessDeniedException ex) {
                    return toolError("CASE_UNAVAILABLE");
                } catch (IllegalArgumentException ex) {
                    return toolError("INVALID_CASE_ID");
                } catch (Exception ex) {
                    return toolError("TOOL_FAILURE");
                }
            });
        }
        return server.build();
    }

    @Bean
    RouterFunction<ServerResponse> investigationMcpRoute(WebMvcStatelessServerTransport transport,
            McpStatelessSyncServer server) {
        return transport.getRouterFunction();
    }

    private static McpSchema.CallToolResult toolError(String code) {
        return McpSchema.CallToolResult.builder().isError(true).addTextContent(code).build();
    }
}
