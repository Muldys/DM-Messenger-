package dmmessenger.client.network;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import dmmessenger.protocol.WireDecodeException;
import java.io.IOException;
import java.io.StringReader;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;

final class ComponentJson {
    private static final int MAX_DEPTH = 32;

    private ComponentJson() { }

    static Component decode(String json, HolderLookup.Provider registries) {
        checkDepth(json);
        try {
            var element = com.google.gson.JsonParser.parseString(json);
            normalizeAdventure(element);
            return net.minecraft.network.chat.ComponentSerialization.CODEC
                    .parse(registries.createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE), element)
                    .getOrThrow(message -> new WireDecodeException("Invalid chat component: " + message));
        } catch (com.google.gson.JsonParseException | IllegalArgumentException | IllegalStateException exception) {
            throw new WireDecodeException("Invalid chat component");
        }
    }

    /** V5 plugin messages retain Adventure's legacy JSON representation. */
    private static void normalizeAdventure(com.google.gson.JsonElement element) {
        if (element.isJsonArray()) {
            for (var child : element.getAsJsonArray()) normalizeAdventure(child);
            return;
        }
        if (!element.isJsonObject()) return;
        var object = element.getAsJsonObject();
        var click = object.remove("clickEvent");
        if (click != null && !object.has("click_event")) {
            if (!click.isJsonObject()) throw new WireDecodeException("Invalid click event");
            var event = click.getAsJsonObject();
            var value = event.remove("value");
            String action = action(event);
            String field = switch (action) {
                case "suggest_command", "run_command" -> "command";
                case "open_url" -> "url";
                case "change_page" -> "page";
                case "open_file" -> "path";
                default -> "value";
            };
            if (value != null) {
                if (action.equals("change_page")) event.addProperty(field, Integer.parseInt(value.getAsString()));
                else event.add(field, value);
            }
            object.add("click_event", event);
        }
        var hover = object.remove("hoverEvent");
        if (hover != null && !object.has("hover_event")) {
            if (!hover.isJsonObject()) throw new WireDecodeException("Invalid hover event");
            var event = hover.getAsJsonObject();
            String action = action(event);
            var contents = event.remove("contents");
            if (contents != null) {
                if (action.equals("show_text")) event.add("value", contents);
                else if (contents.isJsonObject()) {
                    var details = contents.getAsJsonObject();
                    if (action.equals("show_entity") && details.has("type")) {
                        var uuid = details.remove("id");
                        details.add("id", details.remove("type"));
                        if (uuid != null) details.add("uuid", uuid);
                    }
                    for (var entry : details.entrySet()) event.add(entry.getKey(), entry.getValue());
                }
            }
            object.add("hover_event", event);
        }
        for (var entry : object.entrySet()) normalizeAdventure(entry.getValue());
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
