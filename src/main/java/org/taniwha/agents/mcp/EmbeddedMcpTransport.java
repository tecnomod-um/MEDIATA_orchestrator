package org.taniwha.agents.mcp;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.server.McpStatelessServerHandler;
import io.modelcontextprotocol.spec.*;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/** In-process JSON-RPC transport; the official SDK still handles negotiation and dispatch. */
public final class EmbeddedMcpTransport implements McpStatelessServerTransport {
    private final McpStatelessServerTransport http;
    private final McpJsonMapper json;
    private final AtomicBoolean closed=new AtomicBoolean();
    private volatile McpStatelessServerHandler handler;

    public EmbeddedMcpTransport(McpStatelessServerTransport http,McpJsonMapper json) { this.http=http; this.json=json; }
    public void setMcpHandler(McpStatelessServerHandler handler) { this.handler=handler; http.setMcpHandler(handler); }
    public List<String> protocolVersions() { return http.protocolVersions(); }
    public Mono<Void> closeGracefully() { closed.set(true); return http.closeGracefully(); }

    public McpClientTransport connect(McpCaller caller) {
        var context=McpTransportContext.create(Map.of(McpCaller.KEY,caller));
        return new McpClientTransport() {
            private volatile Function<Mono<McpSchema.JSONRPCMessage>,Mono<McpSchema.JSONRPCMessage>> receiver;
            private volatile boolean disconnected;
            public Mono<Void> connect(Function<Mono<McpSchema.JSONRPCMessage>,Mono<McpSchema.JSONRPCMessage>> receiver) {
                this.receiver=receiver; return Mono.empty();
            }
            public Mono<Void> sendMessage(McpSchema.JSONRPCMessage message) {
                return Mono.defer(()->{
                    if(disconnected || closed.get() || handler==null || receiver==null)
                        return Mono.error(new IllegalStateException("MCP transport unavailable"));
                    if(message instanceof McpSchema.JSONRPCRequest request)
                        return handler.handleRequest(context,request).flatMap(response->receiver.apply(Mono.just(response))).then();
                    if(message instanceof McpSchema.JSONRPCNotification notification)
                        return "notifications/initialized".equals(notification.method())?Mono.empty():handler.handleNotification(context,notification);
                    return Mono.error(new IllegalArgumentException("Unexpected MCP message"));
                });
            }
            public <T> T unmarshalFrom(Object data,TypeRef<T> type) {
                return json.convertValue(data,type);
            }
            public List<String> protocolVersions() { return EmbeddedMcpTransport.this.protocolVersions(); }
            public Mono<Void> closeGracefully() { disconnected=true; return Mono.empty(); }
        };
    }
}
