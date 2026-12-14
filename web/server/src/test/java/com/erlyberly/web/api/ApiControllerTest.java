package com.erlyberly.web.api;

import com.erlyberly.web.node.NodeSession;
import com.erlyberly.web.node.SessionContextHolder;
import com.erlyberly.web.node.SessionManager;
import com.erlyberly.web.ws.WsBroker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ApiControllerTest {

    private static final Map<String, Object> STATUS = Map.of(
            "connected", true,
            "summary", "connected to alpha@host",
            "suspended", false,
            "xrefStarted", true,
            "manuallyDisconnected", false,
            "remoteNode", "alpha@host",
            "processCount", 1,
            "procUpdateTime", "2026-11-28T12:34:56"
    );

    private SessionManager sessionManager;
    private NodeSession session;
    private MockMvc mvc;

    @BeforeEach
    void setUp() throws Exception {
        sessionManager = mock(SessionManager.class);
        session = mock(NodeSession.class);
        when(sessionManager.getOrCreate(anyString())).thenReturn(session);
        when(session.status()).thenReturn(STATUS);
        when(session.processes()).thenReturn(List.of(Map.of("pid", "<0.1.0>")));
        when(session.functions(anyString())).thenReturn(List.of(Map.of("module", "sample")));
        when(session.activeTraces()).thenReturn(List.of(Map.of("module", "sample")));
        when(session.traceBuffer()).thenReturn(List.of(Map.of("instanceNum", 7)));
        when(session.seqTraceLogs()).thenReturn(List.of(Map.of("serial", 3)));
        when(session.etsTables()).thenReturn(List.of(Map.of("name", "sample")));
        when(session.etsTableInfo("sample")).thenReturn(Map.of("name", "sample"));
        when(session.erlangMemory()).thenReturn(Map.of("total", 10));
        when(session.callGraph("sample", "run", 1)).thenReturn(Map.of("calls", List.of()));
        when(session.sourceCode("sample", "run", 1)).thenReturn("run() -> ok.");
        when(session.sourceCode("sample", null, null)).thenReturn("module source");
        when(session.abstractCode("sample")).thenReturn("abstract source");
        when(session.crashReports()).thenReturn(List.of(Map.of("pid", "<0.1.0>")));
        when(session.preferences()).thenReturn(Map.of("cookieName", "COOKIE"));
        when(session.shellStart(anyInt(), anyInt())).thenReturn(Map.of("ok", true, "running", true));
        when(session.toggleSuspended()).thenReturn(true);
        mvc = MockMvcBuilders.standaloneSetup(new ApiController(sessionManager, mock(WsBroker.class))).build();
        SessionContextHolder.set(SessionManager.DEFAULT_SESSION);
    }

    @AfterEach
    void clearContext() {
        SessionContextHolder.clear();
    }

    @Test
    void statusUsesDefaultSessionAndReturnsStatusPayload() throws Exception {
        mvc.perform(get("/api/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.connected").value(true))
                .andExpect(jsonPath("$.summary").value("connected to alpha@host"))
                .andExpect(jsonPath("$.processCount").value(1))
                .andExpect(jsonPath("$.procUpdateTime").value("2026-11-28T12:34:56"));

        verify(sessionManager).getOrCreate("default");
    }

    @Test
    void explicitSessionContextSelectsThatSession() throws Exception {
        SessionContextHolder.set("alpha");

        mvc.perform(get("/api/status")).andExpect(status().isOk());

        verify(sessionManager).getOrCreate("alpha");
    }

    @Test
    void connectBindsTrimsAndDefaultsJsonFields() throws Exception {
        mvc.perform(post("/api/connect")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"localNodeName":" local ","remoteNodeName":" remote@host ","cookie":" cookie "}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.remoteNode").value("alpha@host"));
        verify(session).connect("local", "remote@host", "cookie");

        mvc.perform(post("/api/connect")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk());
        verify(session).connect("", "", "");
    }

    @Test
    void disconnectDelegatesAndReturnsStatus() throws Exception {
        mvc.perform(post("/api/disconnect"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.connected").value(true));

        verify(session).disconnect();
    }

    @Test
    void processGetRoutesBindPollingPidAndDefaults() throws Exception {
        mvc.perform(get("/api/processes"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.processes[0].pid").value("<0.1.0>"));
        verify(session, never()).setProcPolling(true);

        mvc.perform(get("/api/processes").param("poll", "true"))
                .andExpect(status().isOk());
        verify(session).setProcPolling(true);

        mvc.perform(get("/api/process/<0.1.0>/state"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/process/<0.1.0>/dictionary"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/process/<0.1.0>/messages"))
                .andExpect(status().isOk());
        verify(session).processState("<0.1.0>");
        verify(session).processDictionary("<0.1.0>");
        verify(session).processMessages("<0.1.0>");
    }

    @Test
    void processPostRoutesBindPollingAndMessageJson() throws Exception {
        mvc.perform(post("/api/processes/polling").param("on", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.polling").value(false));
        verify(session).setProcPolling(false);

        mvc.perform(post("/api/process/<0.1.0>/message")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"type":"call","msg":"hello"}
                                """))
                .andExpect(status().isOk());
        verify(session).sendProcessMessage("<0.1.0>", "call", "hello");
    }

    @Test
    void functionsRouteDefaultsToLoadedAndAcceptsAll() throws Exception {
        mvc.perform(get("/api/functions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.modules[0].module").value("sample"));
        verify(session).functions("loaded");

        mvc.perform(get("/api/functions").param("mode", "all"))
                .andExpect(status().isOk());
        verify(session).functions("all");
    }

    @Test
    void traceRoutesBindJsonAndReturnExistingResponseShapes() throws Exception {
        String traceJson = """
                {"module":"sample","function":"run","arity":1,"exported":true}
                """;

        mvc.perform(post("/api/trace/start").contentType(MediaType.APPLICATION_JSON).content(traceJson))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.traces[0].module").value("sample"));
        verify(session).startTrace("sample", "run", 1, true);

        mvc.perform(post("/api/trace/stop").contentType(MediaType.APPLICATION_JSON).content(traceJson))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        verify(session).stopTrace("sample", "run", 1, true);

        mvc.perform(post("/api/trace/stop-all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        verify(session).stopAllTraces();

        mvc.perform(get("/api/trace/active"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.traces[0].module").value("sample"));
        mvc.perform(get("/api/trace/logs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.logs[0].instanceNum").value(7));
        mvc.perform(delete("/api/trace/logs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        verify(session).clearTraces();

        mvc.perform(post("/api/trace/suspend"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.suspended").value(true));
        verify(session).toggleSuspended();
    }

    @Test
    void sequentialTraceRoutesBindJsonAndReturnLogs() throws Exception {
        mvc.perform(post("/api/seqtrace")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"module":"sample","function":"run","arity":1,"exported":false}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        verify(session).seqTrace("sample", "run", 1, false);

        mvc.perform(get("/api/seqtrace/logs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.logs[0].serial").value(3));
    }

    @Test
    void etsAndMemoryRoutesReturnExistingResponseShapes() throws Exception {
        mvc.perform(get("/api/ets"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tables[0].name").value("sample"));
        mvc.perform(get("/api/ets/sample"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.table.name").value("sample"));
        verify(session).etsTableInfo("sample");

        mvc.perform(get("/api/memory"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memory.total").value(10));
    }

    @Test
    void xrefAndCallGraphRoutesBindAllParameters() throws Exception {
        mvc.perform(post("/api/xref/start"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        verify(session).startXref();

        mvc.perform(get("/api/callgraph")
                        .param("module", "sample").param("function", "run").param("arity", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.graph.calls").isArray());
        verify(session).callGraph("sample", "run", 1);
    }

    @Test
    void sourceRoutesBindOptionalFunctionAndArity() throws Exception {
        mvc.perform(get("/api/source")
                        .param("module", "sample").param("function", "run").param("arity", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("run() -> ok."));
        verify(session).sourceCode("sample", "run", 1);

        mvc.perform(get("/api/source").param("module", "sample"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("module source"));
        verify(session).sourceCode("sample", null, null);

        mvc.perform(get("/api/abstract-code").param("module", "sample"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("abstract source"));
    }

    @Test
    void crashReportRoutesReturnAndClearReports() throws Exception {
        mvc.perform(get("/api/crash-reports"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reports[0].pid").value("<0.1.0>"));
        mvc.perform(delete("/api/crash-reports"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        verify(session).clearCrashReports();
    }

    @Test
    void shellRoutesDelegateWithoutChangingInputRoutingContract() throws Exception {
        mvc.perform(post("/api/shell/start"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.running").value(true));
        // 浏览器终端尺寸随 start 一起下发：pty 尺寸必须跟 xterm 一致，否则 Erlang 光标位置错乱
        mvc.perform(post("/api/shell/start")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cols":132,"rows":40}
                                """))
                .andExpect(status().isOk());
        verify(session).shellStart(132, 40);
        mvc.perform(post("/api/shell/resize")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cols":100,"rows":30}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        verify(session).shellResize(100, 30);
        mvc.perform(post("/api/shell/eval")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"input":"1 + 1."}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        verify(session).shellEval("1 + 1.");
        mvc.perform(post("/api/shell/stop"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        verify(session).shellStop();
    }

    @Test
    void preferenceRoutesReturnAndBindArbitraryJsonValues() throws Exception {
        mvc.perform(get("/api/preferences"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cookieName").value("COOKIE"));
        mvc.perform(put("/api/preferences")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"key":"maxTraceLogs","value":42}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        verify(session).setPreference("maxTraceLogs", 42);
    }

    @Test
    void bindingAndDelegateExceptionsUseUnifiedBadRequestResponse() throws Exception {
        mvc.perform(get("/api/callgraph").param("module", "sample"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());

        when(session.callGraph("sample", "run", 1)).thenThrow(new IllegalStateException("boom"));
        mvc.perform(get("/api/callgraph")
                        .param("module", "sample").param("function", "run").param("arity", "1"))
                .andExpect(status().isBadRequest())
                .andExpect(content().json("{\"error\":\"boom\"}"));
    }
}
