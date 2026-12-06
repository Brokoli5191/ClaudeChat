package brokoli5191.claudechat.api;

import brokoli5191.claudechat.model.UsageRecord;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Turns a 200 response body of the Messages API into an {@link ApiResult} (spec 7). */
public final class ResponseParser {

    private ResponseParser() {}

    public static ApiResult parse(JsonObject root, String requestId) {
        String stop = string(root, "stop_reason");
        UsageRecord usage = usage(root);
        String text = joinText(root);

        if (stop == null) return bad("missing stop_reason", requestId);
        switch (stop) {
            case "end_turn", "stop_sequence" -> {
                return new ApiResult.Success(text, text.isBlank(), usage, requestId);
            }
            case "max_tokens" -> {
                String kept = dropIncompleteLastLine(text);
                return new ApiResult.Success(kept, kept.isBlank(), usage, requestId);
            }
            case "pause_turn" -> {
                // No continuation: Haiku 5.5 rejects a trailing assistant turn.
                return new ApiResult.Success(text, text.isBlank(), usage, requestId);
            }
            case "refusal" -> {
                return new ApiResult.Success("", true, usage, requestId);
            }
            default -> {
                return bad("unexpected stop_reason " + stop, requestId);
            }
        }
    }

    private static ApiResult bad(String detail, String requestId) {
        return new ApiResult.Failure(ApiResult.Kind.BAD_RESPONSE, detail, requestId);
    }

    /**
     * Only text blocks, selected by type. With web search, only the text after the last search
     * block counts: what the model wrote before or between the tool calls ("ich schau kurz nach")
     * is not the answer. Adjacent text blocks are joined with a newline, except at a citation
     * boundary: the API splits one sentence into several blocks there, and a block with
     * {@code citations} continues its neighbour exactly as delivered.
     */
    static String joinText(JsonObject root) {
        JsonElement content = root.get("content");
        if (content == null || !content.isJsonArray()) return "";
        JsonArray blocks = content.getAsJsonArray();
        int start = 0;
        for (int i = 0; i < blocks.size(); i++) {
            if (!blocks.get(i).isJsonObject()) continue;
            String type = string(blocks.get(i).getAsJsonObject(), "type");
            if ("server_tool_use".equals(type) || "web_search_tool_result".equals(type)) start = i + 1;
        }
        StringBuilder sb = new StringBuilder();
        boolean prevCited = false;
        boolean first = true;
        for (int i = start; i < blocks.size(); i++) {
            if (!blocks.get(i).isJsonObject()) continue;
            JsonObject block = blocks.get(i).getAsJsonObject();
            if (!"text".equals(string(block, "type"))) continue;
            String t = string(block, "text");
            if (t == null) continue;
            boolean cited = hasCitations(block);
            if (!first && !prevCited && !cited) sb.append('\n');
            sb.append(t);
            prevCited = cited;
            first = false;
        }
        return sb.toString();
    }

    private static boolean hasCitations(JsonObject block) {
        JsonElement c = block.get("citations");
        return c != null && c.isJsonArray() && !c.getAsJsonArray().isEmpty();
    }

    /** A reply cut off by max_tokens ends mid-line unless it ends with a newline. */
    static String dropIncompleteLastLine(String text) {
        if (text.endsWith("\n")) return text.strip();
        int nl = text.lastIndexOf('\n');
        return nl < 0 ? "" : text.substring(0, nl).strip();
    }

    private static UsageRecord usage(JsonObject root) {
        JsonElement u = root.get("usage");
        if (u == null || !u.isJsonObject()) return UsageRecord.EMPTY;
        JsonObject usage = u.getAsJsonObject();
        long search = 0;
        JsonElement tool = usage.get("server_tool_use");
        if (tool != null && tool.isJsonObject()) search = number(tool.getAsJsonObject(), "web_search_requests");
        return new UsageRecord(
                number(usage, "input_tokens"),
                number(usage, "output_tokens"),
                number(usage, "cache_read_input_tokens"),
                number(usage, "cache_creation_input_tokens"),
                search);
    }

    private static long number(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsLong() : 0;
    }

    private static String string(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }
}
