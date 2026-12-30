package dmmessenger.client.network;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import dmmessenger.protocol.WireDecodeException;
import java.io.IOException;
import java.io.StringReader;
import net.minecraft.network.chat.Component;

final class ComponentJson {
    private static final int MAX_DEPTH = 32;

    private ComponentJson() { }

    static Component decode(String json) {
        checkDepth(json);
        try {
            var element = com.google.gson.JsonParser.parseString(json);
            normalizeEvents(element);
            Component decoded = Component.Serializer.fromJson(element);
            if (decoded == null) throw new WireDecodeException("Invalid chat component");
            return decoded;
        } catch (com.google.gson.JsonParseException | IllegalArgumentException | IllegalStateException exception) {
            throw new WireDecodeException("Invalid chat component");
        }
    }

    /** Accept both Adventure's legacy events and newer component JSON safely. */
    private static void normalizeEvents(com.google.gson.JsonElement element) {
        if (element.isJsonArray()) {
            for (var child : element.getAsJsonArray()) normalizeEvents(child);
            return;
        }
        if (!element.isJsonObject()) return;
        var object = element.getAsJsonObject();
        var modernClick = object.remove("click_event");
        if (modernClick != null && !object.has("clickEvent")) object.add("clickEvent", modernClick);
        var click = object.get("clickEvent");
        if (click != null) {
            if (!click.isJsonObject()) throw new WireDecodeException("Invalid click event");
            var event = click.getAsJsonObject();
            String action = action(event);
            String field = switch (action) {
                case "suggest_command", "run_command" -> "command";
                case "open_url" -> "url";
                case "change_page" -> "page";
                case "open_file" -> "path";
                default -> "value";
            };
            if (!event.has("value") && event.has(field)) event.add("value", event.remove(field));
            var value = event.get("value");
            if (value == null || !value.isJsonPrimitive()) throw new WireDecodeException("Missing click event value");
            if (action.equals("change_page")) Integer.parseInt(value.getAsString());
        }
        var modernHover = object.remove("hover_event");
        if (modernHover != null && !object.has("hoverEvent")) object.add("hoverEvent", modernHover);
        var hover = object.get("hoverEvent");
        if (hover != null) {
            if (!hover.isJsonObject()) throw new WireDecodeException("Invalid hover event");
            var event = hover.getAsJsonObject();
            String action = action(event);
            if (!event.has("contents") && !event.has("value") && action.equals("show_entity") && event.has("uuid")) {
                var details = new com.google.gson.JsonObject();
                details.add("type", event.remove("id"));
                details.add("id", event.remove("uuid"));
                if (event.has("name")) details.add("name", event.remove("name"));
                event.add("contents", details);
            }
        }
        for (var entry : object.entrySet()) normalizeEvents(entry.getValue());
    }

    private static String action(com.google.gson.JsonObject event) {
        var action = event.get("action");
        if (action == null || !action.isJsonPrimitive() || !action.getAsJsonPrimitive().isString()) {
            throw new WireDecodeException("Missing or invalid event action");
        }
        return action.getAsString();
    }

    private static void checkDepth(String json) {
        // Bound nesting before parsing a component tree.
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            int depth = 0;
            while (true) {
                JsonToken token = reader.peek();
                switch (token) {
                    case BEGIN_ARRAY, BEGIN_OBJECT -> {
                        if (++depth > MAX_DEPTH) throw new WireDecodeException("Chat component nesting limit exceeded");
                        if (token == JsonToken.BEGIN_ARRAY) reader.beginArray();
                        else reader.beginObject();
                    }
                    case END_ARRAY -> {
                        reader.endArray();
                        depth--;
                    }
                    case END_OBJECT -> {
                        reader.endObject();
                        depth--;
                    }
                    case NAME -> reader.nextName();
                    case BOOLEAN, NULL, NUMBER, STRING -> reader.skipValue();
                    case END_DOCUMENT -> { return; }
                }
            }
        } catch (IOException exception) {
            throw new WireDecodeException("Invalid chat component");
        }
    }
}
