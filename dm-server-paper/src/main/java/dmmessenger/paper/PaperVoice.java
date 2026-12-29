package dmmessenger.paper;

import dmmessenger.chat.PlayerSnapshot;
import dmmessenger.messenger.MessengerRepository;
import dmmessenger.messenger.VoiceMessageCodec;
import dmmessenger.messenger.VoiceRoutingPolicy;
import dmmessenger.messenger.VoiceStorage;
import dmmessenger.protocol.Messages;
import dmmessenger.security.InFlightGate;
import dmmessenger.security.InputRules;
import dmmessenger.security.RequestGuard;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** File work stays on the bounded worker; live access checks stay on Paper's main thread. */
final class PaperVoice {
    private final PaperRuntime runtime;
    private final Map<Path, VoiceStorage> storages = new java.util.concurrent.ConcurrentHashMap<>();
    private final InFlightGate downloads = new InFlightGate();
    PaperVoice(PaperRuntime runtime) { this.runtime = runtime; }

    private VoiceStorage storage(String relative) {
        Path root = runtime.directory.resolve(relative).normalize();
        VoiceStorage storage = storages.computeIfAbsent(root, unused -> new VoiceStorage(runtime.directory, relative));
        storage.configureMaxBytes(runtime.config().security().limits().maxVoiceBytes());
        return storage;
    }

    void upload(Player sender, Messages.VoiceSend upload) {
        var options = runtime.config().messenger();
        if (!InputRules.text(upload.targetUuid(), InputRules.MAX_TARGET, false) || upload.audioData() == null
                || !canUpload(sender, upload)
                || !runtime.guard().allow(sender.getUniqueId(), RequestGuard.Action.VOICE_UPLOAD)
                || !runtime.guard().reserveVoice(sender.getUniqueId(), options.voiceCooldownSeconds()) || runtime.muted(sender)) return;
        long session = runtime.session(sender);
        // UPLOAD_BYTES is charged by transport before fragment allocation.
        runtime.file(() -> VoiceMessageCodec.isValid(upload.audioData(), options.maxVoiceSeconds() * 1000)
                        && VoiceMessageCodec.durationMs(upload.audioData()) == upload.durationMs())
                .whenComplete((valid, error) -> runtime.execute(() -> {
                    if (error != null || !Boolean.TRUE.equals(valid) || !runtime.current(sender, session) || !canUpload(sender, upload) || runtime.muted(sender)) return;
                    if (VoiceRoutingPolicy.isChannelTarget(upload.targetUuid())) route(sender, session, upload, upload.targetUuid(), selected -> {
                        if (selected == null) return;
                        if (selected.denial() != null) { denied(sender, selected); return; }
                        persistChannel(sender, session, upload, selected);
                    });
                    else {
                        UUID peer = PaperMessenger.uuid(upload.targetUuid());
                        if (peer == null) return;
                        runtime.privateMessages.sendVoice(sender.getUniqueId(), peer, peer.toString(), "Voice message",
                                upload.durationMs(), () -> runtime.current(sender, session) && canUpload(sender, upload), () -> saveVoice(sender, upload));
                    }
                }));
    }

    private void denied(Player sender, VoiceRoutingPolicy.Route route) {
        String key = route != null && route.denial() == VoiceRoutingPolicy.Denial.GROUP_DISABLED
                ? "dmmessenger.voice.disabled_group" : "dmmessenger.voice.disabled_chat";
        sender.sendMessage(PaperText.translatableNotice(key, "Голосовые сообщения в этом чате отключены."));
    }

    private boolean canUpload(Player sender, Messages.VoiceSend upload) {
        return runtime.current(sender) && runtime.hasClient(sender.getUniqueId())
                && VoiceRoutingPolicy.acceptsUpload(runtime.config(), upload.audioData().length, upload.durationMs());
    }

    private List<PlayerSnapshot> players() {
        return Bukkit.getOnlinePlayers().stream().map(runtime::snapshot).filter(Objects::nonNull).toList();
    }
    private boolean allowed(UUID id, String node) { Player player = Bukkit.getPlayer(id); return runtime.current(player) && runtime.allowed(player, node); }
    private void route(Player sender, long session, Messages.VoiceSend upload, String target, Consumer<VoiceRoutingPolicy.Route> result) {
        if (!runtime.current(sender, session) || !canUpload(sender, upload) || runtime.muted(sender)) { result.accept(null); return; }
        if (target.startsWith("group:")) {
            long id;
            try { id = Long.parseLong(target.substring(6)); } catch (NumberFormatException invalid) { result.accept(null); return; }
            runtime.groups().getGroupDetails(id).whenComplete((details, error) -> runtime.execute(() -> {
                if (error != null || details == null || !runtime.current(sender, session) || !canUpload(sender, upload) || runtime.muted(sender)) { result.accept(null); return; }
                result.accept(VoiceRoutingPolicy.group(runtime.config(), details, runtime.snapshot(sender), players(), runtime::hasClient));
            }));
        } else result.accept(VoiceRoutingPolicy.channel(runtime.config(), target, runtime.globalDefault(sender.getUniqueId()),
                runtime.snapshot(sender), players(), runtime::hasClient, this::allowed));
    }

    private CompletableFuture<Long> saveVoice(Player sender, Messages.VoiceSend upload) {
        var options = runtime.config().messenger();
        UUID id = sender.getUniqueId();
        return runtime.file(() -> {
            try { return storage(options.voiceStorageDir()).save(id, upload.audioData(), options.maxVoiceStorageMb()); }
            catch (Exception error) { throw new java.util.concurrent.CompletionException(error); }
        }).thenCompose(file -> runtime.messenger.saveVoiceNote(id, file, upload.durationMs(), upload.audioData().length));
    }

    private void persistChannel(Player sender, long session, Messages.VoiceSend upload, VoiceRoutingPolicy.Route initial) {
        UUID senderId = sender.getUniqueId();
        String senderName = sender.getName();
        String target = VoiceRoutingPolicy.target(initial);
        saveVoice(sender, upload).whenComplete((voiceId, error) -> runtime.execute(() -> {
            if (error != null) { runtime.logFailure("Cannot save voice", error); return; }
            route(sender, session, upload, target, beforeSave -> {
                if (beforeSave == null || beforeSave.denial() != null) return;
                List<UUID> viewers = VoiceRoutingPolicy.retainedRecipients(initial, beforeSave).stream().map(PlayerSnapshot::uuid).toList();
                runtime.messenger.saveChannelVoice(initial.channelType(), initial.channelKey(), initial.subType(), senderId, senderName,
                        voiceId, upload.durationMs(), viewers).whenComplete((recording, saveError) -> runtime.execute(() -> {
                    if (saveError != null) { runtime.logFailure("Cannot save channel voice", saveError); return; }
                    if (recording == null) return;
                    route(sender, session, upload, target, current -> {
                        if (current == null || current.denial() != null) return;
                        var saved = recording.message();
                        Set<UUID> recordedViewers = Set.copyOf(recording.viewers());
                        String duration = String.format(java.util.Locale.ROOT, "%d:%02d", upload.durationMs() / 60000, upload.durationMs() / 1000 % 60);
                        Component button = Component.translatable("dmmessenger.voice.play", Component.text(duration))
                                .fallback("[▶ Голосовое %s]").color(TextColor.color(0x75B7FF))
                                .clickEvent(ClickEvent.suggestCommand("__dm_voice:" + voiceId));
                        var definition = runtime.config().channels().get(initial.subType());
                        String template = definition == null ? "{player}: {message}" : definition.format();
                        Component line = runtime.format(sender, initial.subType(), template, "", null, button);
                        boolean listener = false;
                        for (var recipient : VoiceRoutingPolicy.retainedRecipients(initial, current)) {
                            if (!recordedViewers.contains(recipient.uuid())) continue;
                            Player player = Bukkit.getPlayer(recipient.uuid());
                            if (!runtime.current(player) || !runtime.hasClient(recipient.uuid())) continue;
                            if (!recipient.uuid().equals(senderId)) listener = true;
                            runtime.deliver(player, initial.dialogId(), line);
                            runtime.send(recipient.uuid(), new Messages.MessengerEvent(initial.dialogId(), PaperMessenger.title(initial.dialogId()), "", true,
                                    PaperMessenger.channelEntry(saved, recipient.uuid())));
                        }
                        if (initial.subType().equals("local") && !listener && runtime.config().channels().get("local").notifyNoReceivers())
                            runtime.notice(sender, runtime.config().message("local.no_receivers"));
                    });
                }));
            });
        }));
    }

    void download(Player player, long id) {
        if (!canDownload(player) || id <= 0
                || !runtime.guard().allow(player.getUniqueId(), RequestGuard.Action.VOICE_DOWNLOAD)) return;
        long session = runtime.session(player);
        var security = runtime.config().security();
        var lease = downloads.acquire(player.getUniqueId(), id, security.concurrentDownloads(), security.globalConcurrentDownloads());
        if (lease == null) return;
        String directory = runtime.config().messenger().voiceStorageDir();
        runtime.messenger.getAuthorizedVoiceNote(id, player.getUniqueId()).whenComplete((meta, error) -> {
            if (!runtime.active()) { lease.close(); return; }
            runtime.execute(() -> {
                if (error != null || meta == null || !runtime.current(player, session) || !canDownload(player) || !canRead(player, meta)) { lease.close(); return; }
                runtime.file(() -> {
                    try { return storage(directory).load(meta.fileName()); }
                    catch (Exception failure) { throw new java.util.concurrent.CompletionException(failure); }
                }).thenCompose(bytes -> runtime.messenger.getAuthorizedVoiceNote(id, player.getUniqueId())
                        .thenApply(current -> new Download(bytes, current)))
                        .whenComplete((download, failure) -> {
                            if (!runtime.active()) { lease.close(); return; }
                            runtime.execute(() -> {
                                try {
                                    if (failure != null || !meta.equals(download.meta()) || !runtime.current(player, session) || !canDownload(player) || !canRead(player, meta)
                                            || !directory.equals(runtime.config().messenger().voiceStorageDir())
                                            || download.bytes().length > runtime.config().security().limits().maxVoiceBytes()
                                            || !runtime.guard().allow(player.getUniqueId(), RequestGuard.Action.DOWNLOAD_BYTES, download.bytes().length)) return;
                                    runtime.send(player.getUniqueId(), new Messages.VoiceData(id, download.meta().durationMs(), download.bytes()));
                                } finally { lease.close(); }
                            });
                        });
            });
        });
    }

    private boolean canDownload(Player player) {
        return runtime.current(player) && runtime.hasClient(player.getUniqueId()) && VoiceRoutingPolicy.enabled(runtime.config());
    }
    private boolean canRead(Player player, MessengerRepository.VoiceMeta meta) {
        return VoiceRoutingPolicy.canRead(runtime.config(), meta.channelType(), player.getUniqueId(), this::allowed);
    }
    private record Download(byte[] bytes, MessengerRepository.VoiceMeta meta) { }
}
