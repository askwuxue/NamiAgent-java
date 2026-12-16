package com.namiagent.lesson02;

import com.namiagent.common.ChatRequest;
import com.namiagent.common.ChatResponse;
import com.namiagent.common.OpenAiCompatibleClient;
import com.namiagent.common.OpenAiCompatibleClient.Exchange;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 只在内存里保留最近一轮的报文，查看详情不会重发请求或重新执行工具。 */
final class ModelLog {
    private final List<Exchange> calls = new ArrayList<>();
    private final PrintStream out;

    ModelLog(PrintStream out) {
        this.out = out;
    }

    void clear() {
        calls.clear();
    }

    ChatResponse create(OpenAiCompatibleClient client, ChatRequest request) {
        int step = calls.size() + 1;
        int tools = request.tools() == null ? 0 : request.tools().size();
        out.println(">>> 请求 #" + step + " · " + request.model() + " · " + request.messages().size()
                + " 条消息 · " + tools + " 个可用工具");
        ChatResponse reply = client.create(request, calls::add);
        String action = reply.message().hasToolCalls()
                ? reply.message().toolCalls().size() + " 次工具调用" : "返回文本";
        String usage = reply.usage() == null ? ""
                : " · 输入 " + reply.promptTokens() + " / 输出 " + reply.completionTokens() + " tokens";
        out.println("<<< 响应 #" + step + " · HTTP " + calls.getLast().statusCode() + " · " + action + usage);
        return reply;
    }

    void show(String number) {
        if (calls.isEmpty()) {
            out.println("还没有报文，先输入一个任务。");
            return;
        }
        int step;
        try {
            step = number.isEmpty() ? calls.size() : Integer.parseInt(number);
        } catch (NumberFormatException e) {
            step = 0;
        }
        if (step < 1 || step > calls.size()) {
            out.println("用法：/json [编号]，上一轮的调用编号为 1 到 " + calls.size() + "。");
            return;
        }
        String json = calls.get(step - 1).prettyJson();
        if (out != System.out || System.console() == null) {
            out.println(json);
            return;
        }
        try {
            view(json);
        } catch (IOException e) {
            out.println("无法打开 Vim 折叠视图，直接显示报文。");
            out.println(json);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void view(String json) throws IOException, InterruptedException {
        // Vim 从管道读 JSON，从终端读按键。只读、不加载个人配置、不写交换文件和历史。
        Process viewer = new ProcessBuilder("vim", "-Nu", "NONE", "-i", "NONE", "-n", "-M", "-Z",
                "--not-a-term", "--cmd", "set nomodeline t_u7= t_RV= shortmess+=F",
                "-c", "syntax on",
                "-c", "set ft=json foldmethod=syntax foldlevel=2 laststatus=2 noshowcmd",
                "-c", "let &fillchars='fold: ,eob: '",
                "-c", "let &foldtext=\"getline(v:foldstart) . ' … ' . trim(getline(v:foldend))"
                        + " . '   · ' . (v:foldend - v:foldstart + 1) . ' 行'\"",
                "-c", "nnoremap <silent><expr> <Space> foldclosed('.') == -1 ? 'zc' : 'zO'",
                "-c", "nmap <silent> m :call search('^    \"messages\":', 'w')<CR><Space>",
                "-c", "nmap <silent> t :call search('^    \"tools\":', 'w')<CR><Space>",
                "-c", "nnoremap <silent> q :qa!<CR>",
                "-c", "let &statusline='  m 消息   t 工具   ↑↓ 移动   空格 展开/收起   q 返回对话'",
                "-c", "call search('^    \"messages\":', 'w')", "-")
                .redirectOutput(ProcessBuilder.Redirect.INHERIT)
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
        try {
            try (var input = viewer.getOutputStream()) {
                input.write(json.getBytes(StandardCharsets.UTF_8));
            }
            if (viewer.waitFor() != 0) {
                throw new IOException("Vim 退出异常");
            }
        } finally {
            viewer.destroy();
        }
    }
}
