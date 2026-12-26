package com.manoj.agentgateway.web;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end tests in demo mode (see src/test/resources/application.yml),
 * where identity comes from X-Demo-* headers.
 */
@SpringBootTest
@AutoConfigureMockMvc
class McpControllerTest {

    @Autowired
    private MockMvc mockMvc;

    private static final String TOOLS_LIST = """
            {"jsonrpc":"2.0","id":1,"method":"tools/list"}""";

    @Test
    void toolsListIsFilteredByRole() throws Exception {
        // agent-user may use ping, but must not even see delete_record
        // (agent-admin) or echo (needs the tools:echo scope).
        mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Demo-User", "alice")
                        .header("X-Demo-Roles", "agent-user")
                        .content(TOOLS_LIST))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("ping")))
                .andExpect(content().string(not(containsString("delete_record"))))
                .andExpect(content().string(not(containsString("echo"))));
    }

    @Test
    void adminSeesSensitiveToolInList() throws Exception {
        mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Demo-User", "admin-agent")
                        .header("X-Demo-Roles", "agent-admin,agent-user")
                        .content(TOOLS_LIST))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("delete_record")));
    }

    @Test
    void allowedToolCallExecutes() throws Exception {
        mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Demo-User", "alice")
                        .header("X-Demo-Roles", "agent-user")
                        .content("""
                                {"jsonrpc":"2.0","id":2,"method":"tools/call",
                                 "params":{"name":"ping","arguments":{}}}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.status").value("ok"))
                .andExpect(jsonPath("$.result.output.pong").value(true));
    }

    @Test
    void unauthorisedToolCallIsDenied() throws Exception {
        mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Demo-User", "mallory")
                        .header("X-Demo-Roles", "agent-user")
                        .content("""
                                {"jsonrpc":"2.0","id":3,"method":"tools/call",
                                 "params":{"name":"delete_record",
                                           "arguments":{"recordId":"42"}}}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.error.data.decision").value("DENY"));
    }

    @Test
    void sensitiveToolCallRequiresApproval() throws Exception {
        mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Demo-User", "admin-agent")
                        .header("X-Demo-Roles", "agent-admin")
                        .content("""
                                {"jsonrpc":"2.0","id":4,"method":"tools/call",
                                 "params":{"name":"delete_record",
                                           "arguments":{"recordId":"42"}}}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.status")
                        .value("approval_required"))
                .andExpect(jsonPath("$.result.approvalId").exists());
    }
}
