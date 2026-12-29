package dmmessenger.server;

import net.minecraft.network.chat.Component;

/** Player-owned list-name state is also read when a late viewer receives its initial player info. */
public interface PlayerListNameOverride {
    Component dmmessenger$listName();
    boolean dmmessenger$setListName(Component name);
}
