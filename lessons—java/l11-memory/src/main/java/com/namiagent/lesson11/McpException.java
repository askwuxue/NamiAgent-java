package com.namiagent.lesson11;

/**
 * MCP 协议错误（对应原版 mcp_client.py 的 MCPError）。
 *
 * <p>用非受检异常：调用方都是「工具执行 → 文本」的错误通道（ToolRegistry.execute 会兜底捕获），
 * 强迫每一层声明受检异常只会让注册工具的 lambda 变得啰嗦。
 */
public final class McpException extends RuntimeException {

    public McpException(String message) {
        super(message);
    }

    public McpException(String message, Throwable cause) {
        super(message, cause);
    }
}
