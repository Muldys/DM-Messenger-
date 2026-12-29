package dmmessenger.voice.plasmo;

import dmmessenger.voice.group.VoiceGroupControl;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Compatibility projection for the official pv-addon-groups 2.0 GUI, protocol 1. */
final class PvGroupsProtocol {
    static final String CHANNEL = "pv_addon_groups:channel";
    static final String MASK = "••••••••";
    private PvGroupsProtocol() { }
    record Command(String type, String requestId, VoiceGroupControl.Request request) { }

    static Command command(UUID player, UUID session, byte[] bytes) throws IOException {
        var envelope = PvGroupsCodec.request(bytes);
        var body = envelope.body(); String type = envelope.type();
        VoiceGroupControl.Action action;
        UUID group = null, target = null; String name = null, password = null;
        switch (type) {
            case "handshake" -> {
                if (PvGroupsCodec.integer(body, "protocolVersion") < 1 || PvGroupsCodec.integer(body, "minProtocolVersion") > 1)
                    throw new IOException("Groups protocol mismatch");
                return new Command(type, envelope.requestId(), null);
            }
            case "browse" -> action = VoiceGroupControl.Action.LIST;
            case "state_request" -> action = VoiceGroupControl.Action.DETAILS;
            case "create" -> {
                action = VoiceGroupControl.Action.CREATE;
                name = "PV-" + UUID.randomUUID().toString().substring(0, 8);
            }
            case "join" -> {
                action = VoiceGroupControl.Action.JOIN;
                group = PvGroupsCodec.uuid(body, "groupId", false);
                password = PvGroupsCodec.text(body, "password", 128, true);
            }
            case "leave" -> action = VoiceGroupControl.Action.LEAVE;
            case "delete" -> { action = VoiceGroupControl.Action.DELETE; group = PvGroupsCodec.uuid(body, "groupId", false); }
            case "kick", "transfer" -> {
                action = type.equals("kick") ? VoiceGroupControl.Action.KICK : VoiceGroupControl.Action.TRANSFER;
                group = PvGroupsCodec.uuid(body, "groupId", false); target = PvGroupsCodec.uuid(body, "playerId", false);
            }
            case "update_settings" -> {
                action = VoiceGroupControl.Action.UPDATE_SETTINGS;
                group = PvGroupsCodec.uuid(body, "groupId", false);
                name = PvGroupsCodec.text(body, "name", 128, true);
                password = PvGroupsCodec.text(body, "password", 128, true);
                // This display placeholder is never a password or a join authorization token.
                if (MASK.equals(password)) password = null;
                if (body.get("permissions") instanceof Collection<?> permissions && !permissions.isEmpty()
                        || body.get("persistent") != null && !Boolean.FALSE.equals(body.get("persistent")))
                    throw new IOException("Unsupported groups setting");
            }
            default -> { return new Command(type, envelope.requestId(), null); }
        }
        return new Command(type, envelope.requestId(), new VoiceGroupControl.Request(player, session, action,
                group, name, password, target, envelope.requestId()));
    }
    static byte[] handshake(String requestId) {
        return PvGroupsCodec.envelope("handshake_response", requestId, Map.of("protocolVersion", 1, "minProtocolVersion", 1));
    }
    static byte[] response(Command command, UUID viewer, VoiceGroupControl.Snapshot snapshot) {
        if (command.type().equals("browse")) return PvGroupsCodec.envelope("browse_response", command.requestId(),
                Map.of("groups", snapshot.groups().stream().map(PvGroupsProtocol::summary).toList()));
        if (command.type().equals("state_request")) return PvGroupsCodec.envelope("state", command.requestId(), state(viewer, snapshot));
        return PvGroupsCodec.envelopeBytes(command.type() + "_result", command.requestId(),
                PvGroupsCodec.result(result(snapshot.message())));
    }
    static byte[] denied(Command command) {
        return PvGroupsCodec.envelopeBytes(command.type() + "_result", command.requestId(), PvGroupsCodec.result("no_permission"));
    }
    static byte[] push(UUID viewer, VoiceGroupControl.Snapshot snapshot) {
        return PvGroupsCodec.envelope("state_changed", null, Map.of("state", state(viewer, snapshot)));
    }
    static Map<String,Object> state(UUID viewer, VoiceGroupControl.Snapshot snapshot) {
        Object current = snapshot.groups().stream().filter(group -> group.id().equals(snapshot.joinedGroup()))
                .findFirst().map(group -> details(viewer, group)).orElse(null);
        var state = new LinkedHashMap<String,Object>(); state.put("current", current); state.put("invites", List.of());
        state.put("capabilities", Map.of("canCreate", true, "canBrowse", true, "canLeave", current != null,
                "minNameLength", 1, "maxNameLength", 24, "remoteInviteSearch", false));
        return state;
    }
    static Map<String,Object> details(UUID viewer, VoiceGroupControl.Group group) {
        var details = new LinkedHashMap<String,Object>(); details.put("summary", summary(group));
        details.put("members", group.members().stream().map(member -> player(member.playerId(), member.name())).toList());
        boolean owner = viewer.equals(group.ownerId());
        boolean moderator = group.members().stream().anyMatch(member -> viewer.equals(member.playerId()) && member.moderator());
        details.put("actions", owner ? List.of("KICK", "TRANSFER", "DELETE", "SET_NAME", "SET_PASSWORD")
                : moderator ? List.of("KICK") : List.of());
        if (owner && group.passwordProtected()) details.put("password", MASK);
        return details;
    }
    static Map<String,Object> summary(VoiceGroupControl.Group group) {
        var summary = new LinkedHashMap<String,Object>(); summary.put("id", PvGroupsCodec.uuid(group.id()));
        summary.put("name", group.name()); summary.put("owner", player(group.ownerId(), group.ownerName()));
        summary.put("hasPassword", group.passwordProtected()); summary.put("persistent", false); summary.put("restricted", false);
        summary.put("onlineCount", group.members().size()); summary.put("playerCount", group.members().size());
        summary.put("joinState", group.passwordProtected() ? "PASSWORD" : "JOINABLE"); return summary;
    }
    private static Map<String,Object> player(UUID id, String name) {
        return Map.of("profile", Map.of("id", PvGroupsCodec.uuid(id), "name", name, "properties", List.of()), "online", true);
    }
    private static String result(String message) {
        return switch (message) {
            case "OK" -> "success";
            case "WRONG_PASSWORD", "PASSWORD_REQUIRED" -> "wrong_password";
            case "NOT_FOUND" -> "group_not_found";
            case "BUSY" -> "already_in_group";
            default -> "no_permission";
        };
    }
}
