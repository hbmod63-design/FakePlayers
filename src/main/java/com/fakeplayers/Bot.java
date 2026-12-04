package com.fakeplayers;

import org.bukkit.Location;
import org.bukkit.inventory.ItemStack;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public class Bot {
    public final String name;
    public final UUID uuid;
    public final int entityId;
    public boolean online = false;
    public boolean moving = false;
    public Location loc;
    public final ItemStack[] items = new ItemStack[54];
    public final Set<UUID> seen = new HashSet<>();

    public Bot(String name, UUID uuid, int entityId) {
        this.name = name;
        this.uuid = uuid;
        this.entityId = entityId;
    }
}
