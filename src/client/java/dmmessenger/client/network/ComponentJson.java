package dmmessenger.client.network;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import dmmessenger.protocol.WireDecodeException;
import net.minecraft.registry.RegistryWrapper;
import net.minecraft.text.Text;

import java.io.IOException;
import java.io.StringReader;

final class ComponentJson {
    private static final int MAX_DEPTH = 32;

    private ComponentJson() { }

    static Text decode(String json, RegistryWrapper.WrapperLookup registries) {
        checkDepth(json);
        Text text = Text.Serialization.fromJson(json, registries);
        if (text == null) throw new WireDecodeException("Missing chat component");
        return text;
    }

    private static void checkDepth(String json) {
        // Vanilla's Gson parser accepts lenient syntax. Check the same structure we will decode.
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
