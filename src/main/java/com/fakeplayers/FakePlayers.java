package com.fakeplayers;

import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.ProtocolLibrary;
import com.comphenix.protocol.ProtocolManager;
import com.comphenix.protocol.events.PacketContainer;
import com.comphenix.protocol.wrappers.EnumWrappers;
import com.comphenix.protocol.wrappers.Pair;
import com.comphenix.protocol.wrappers.PlayerInfoData;
import com.comphenix.protocol.wrappers.WrappedChatComponent;
import com.comphenix.protocol.wrappers.WrappedGameProfile;
import com.destroystokyo.paper.event.server.PaperServerListPingEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

public class FakePlayers extends JavaPlugin implements Listener, TabExecutor {

    private static final LegacyComponentSerializer LEG = LegacyComponentSerializer.legacyAmpersand();
    private static final Pattern NAME_RE = Pattern.compile("[A-Za-z0-9_]{3,16}");
    private static final List<String> SUBS = List.of("create", "connect", "disconnect", "delete",
            "connectall", "disconnectall", "inventory", "command", "msg", "move");

    private ProtocolManager pm;
    private final Map<String, Bot> bots = new LinkedHashMap<>();
    private File file;
    private BukkitTask queueTask;
    private int idCounter = 1_900_000_000;

    // ===================== Inventory holder =====================
    private static class BotHolder implements InventoryHolder {
        final Bot bot;
        Inventory inv;
        BotHolder(Bot bot) { this.bot = bot; }
        @Override public Inventory getInventory() { return inv; }
    }

    // ===================== Enable / Disable =====================
    @Override
    public void onEnable() {
        pm = ProtocolLibrary.getProtocolManager();
        getDataFolder().mkdirs();
        file = new File(getDataFolder(), "bots.yml");
        load();
        getCommand("fp").setExecutor(this);
        getCommand("fp").setTabCompleter(this);
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimer(this, this::track, 20L, 20L);
        getLogger().info("FakePlayers enabled with " + bots.size() + " bots.");
    }

    // ===================== Save / Load =====================
    private void load() {
        if (!file.exists()) return;
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection s = cfg.getConfigurationSection("bots");
        if (s == null) return;
        for (String key : s.getKeys(false)) {
            Bot b = new Bot(key, UUID.fromString(s.getString(key + ".uuid")), idCounter++);
            List<?> l = s.getList(key + ".items");
            if (l != null) {
                for (int i = 0; i < l.size() && i < 54; i++) {
                    if (l.get(i) instanceof ItemStack it) b.items[i] = it;
                }
            }
            bots.put(key.toLowerCase(), b);
        }
    }

    private void save() {
        YamlConfiguration cfg = new YamlConfiguration();
        for (Bot b : bots.values()) {
            cfg.set("bots." + b.name + ".uuid", b.uuid.toString());
            cfg.set("bots." + b.name + ".items", Arrays.asList(b.items));
        }
        try {
            cfg.save(file);
        } catch (IOException e) {
            getLogger().warning("Could not save bots.yml: " + e.getMessage());
        }
    }

    // ===================== Packets =====================
    private void send(Player p, PacketContainer packet) {
        try {
            pm.sendServerPacket(p, packet);
        } catch (Exception e) {
            getLogger().warning("Packet error: " + e.getMessage());
        }
    }

    private void tabAdd(Bot b, Player to) {
        PacketContainer p = pm.createPacket(PacketType.Play.Server.PLAYER_INFO);
        p.getPlayerInfoActions().write(0, EnumSet.of(
                EnumWrappers.PlayerInfoAction.ADD_PLAYER,
                EnumWrappers.PlayerInfoAction.UPDATE_LISTED,
                EnumWrappers.PlayerInfoAction.UPDATE_LATENCY,
                EnumWrappers.PlayerInfoAction.UPDATE_GAME_MODE));
        PlayerInfoData d = new PlayerInfoData(b.uuid, 40, true,
                EnumWrappers.NativeGameMode.SURVIVAL,
                new WrappedGameProfile(b.uuid, b.name),
                WrappedChatComponent.fromText(b.name));
        p.getPlayerInfoDataLists().write(1, List.of(d));
        send(to, p);
    }

    private void tabRemove(Bot b, Player to) {
        PacketContainer p = pm.createPacket(PacketType.Play.Server.PLAYER_INFO_REMOVE);
        p.getUUIDLists().write(0, List.of(b.uuid));
        send(to, p);
    }

    private void spawn(Bot b, Player to) {
        Location l = b.loc;
        PacketContainer p = pm.createPacket(PacketType.Play.Server.SPAWN_ENTITY);
        p.getIntegers().write(0, b.entityId);
        p.getUUIDs().write(0, b.uuid);
        p.getEntityTypeModifier().write(0, EntityType.PLAYER);
        p.getDoubles().write(0, l.getX()).write(1, l.getY()).write(2, l.getZ());
        p.getBytes().write(1, toAngle(l.getYaw()));
        send(to, p);
        sendEquipment(b, to);
    }

    private void destroy(Bot b, Player to) {
        PacketContainer p = pm.createPacket(PacketType.Play.Server.ENTITY_DESTROY);
        p.getIntLists().write(0, List.of(b.entityId));
        send(to, p);
    }

    private ItemStack nz(ItemStack i) {
        return i == null ? new ItemStack(Material.AIR) : i;
    }

    private void sendEquipment(Bot b, Player to) {
        PacketContainer p = pm.createPacket(PacketType.Play.Server.ENTITY_EQUIPMENT);
        p.getIntegers().write(0, b.entityId);
        List<Pair<EnumWrappers.ItemSlot, ItemStack>> list = new ArrayList<>();
        list.add(new Pair<>(EnumWrappers.ItemSlot.HEAD, nz(b.items[0])));
        list.add(new Pair<>(EnumWrappers.ItemSlot.CHEST, nz(b.items[1])));
        list.add(new Pair<>(EnumWrappers.ItemSlot.LEGS, nz(b.items[2])));
        list.add(new Pair<>(EnumWrappers.ItemSlot.FEET, nz(b.items[3])));
        list.add(new Pair<>(EnumWrappers.ItemSlot.OFFHAND, nz(b.items[4])));
        list.add(new Pair<>(EnumWrappers.ItemSlot.MAINHAND, nz(b.items[5])));
        p.getSlotStackPairLists().write(0, list);
        send(to, p);
    }

    private byte toAngle(float deg) {
        return (byte) (int) (deg * 256.0f / 360.0f);
    }

    // ===================== Bot logic =====================
    private Bot get(String name) {
        return bots.get(name.toLowerCase());
    }

    private int onlineBots() {
        int c = 0;
        for (Bot b : bots.values()) if (b.online) c++;
        return c;
    }

    private void connect(Bot b, Location at) {
        if (b.online) return;
        if (at != null) b.loc = at.clone();
        if (b.loc == null) b.loc = Bukkit.getWorlds().get(0).getSpawnLocation();
        b.online = true;
        for (Player p : Bukkit.getOnlinePlayers()) tabAdd(b, p);
        Bukkit.broadcast(Component.translatable("multiplayer.player.joined",
                NamedTextColor.YELLOW, Component.text(b.name)));
    }

    private void disconnect(Bot b) {
        if (!b.online) return;
        b.online = false;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (b.seen.contains(p.getUniqueId())) destroy(b, p);
            tabRemove(b, p);
        }
        b.seen.clear();
        Bukkit.broadcast(Component.translatable("multiplayer.player.left",
                NamedTextColor.YELLOW, Component.text(b.name)));
    }

    /** Show / hide the bot body for players who come near it. */
    private void track() {
        for (Bot b : bots.values()) {
            if (!b.online) continue;
            World w = b.loc.getWorld();
            for (Player p : Bukkit.getOnlinePlayers()) {
                boolean in = p.getWorld().equals(w)
                        && p.getLocation().distanceSquared(b.loc) <= 3600;
                if (in && b.seen.add(p.getUniqueId())) spawn(b, p);
                else if (!in && b.seen.remove(p.getUniqueId())) destroy(b, p);
            }
        }
    }

    private void startQueue(boolean connecting, Location at) {
        if (queueTask != null) queueTask.cancel();
        Deque<Bot> q = new ArrayDeque<>();
        for (Bot b : bots.values()) if (b.online != connecting) q.add(b);
        if (q.isEmpty()) return;
        queueTask = new BukkitRunnable() {
            @Override public void run() {
                Bot b = q.poll();
                if (b == null) { cancel(); return; }
                if (connecting) connect(b, at); else disconnect(b);
            }
        }.runTaskTimer(this, 0L, 200L); // 200 tick = 10 seconds
    }

    private void move(Bot b) {
        if (b.moving) return;
        b.moving = true;
        new BukkitRunnable() {
            int n = 0;
            @Override public void run() {
                if (!b.online || n++ >= 6) { b.moving = false; cancel(); return; }
                step(b);
            }
        }.runTaskTimer(this, 0L, 10L);
    }

    private void step(Bot b) {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        Location l = b.loc;
        for (int i = 0; i < 10; i++) {
            double angle = r.nextDouble() * Math.PI * 2;
            double nx = l.getX() - Math.sin(angle);
            double nz = l.getZ() + Math.cos(angle);
            double ny = l.getWorld().getHighestBlockYAt((int) Math.floor(nx), (int) Math.floor(nz)) + 1;
            if (Math.abs(ny - l.getY()) > 1.5) continue;

            short dx = (short) Math.round((nx - l.getX()) * 4096);
            short dy = (short) Math.round((ny - l.getY()) * 4096);
            short dz = (short) Math.round((nz - l.getZ()) * 4096);
            float yaw = (float) Math.toDegrees(angle);
            l.add(dx / 4096.0, dy / 4096.0, dz / 4096.0);
            l.setYaw(yaw);

            for (Player p : Bukkit.getOnlinePlayers()) {
                if (!b.seen.contains(p.getUniqueId())) continue;
                PacketContainer m = pm.createPacket(PacketType.Play.Server.REL_ENTITY_MOVE_LOOK);
                m.getIntegers().write(0, b.entityId);
                m.getShorts().write(0, dx).write(1, dy).write(2, dz);
                m.getBytes().write(0, toAngle(yaw)).write(1, (byte) 0);
                m.getBooleans().write(0, true);
                send(p, m);

                PacketContainer h = pm.createPacket(PacketType.Play.Server.ENTITY_HEAD_ROTATION);
                h.getIntegers().write(0, b.entityId);
                h.getBytes().write(0, toAngle(yaw));
                send(p, h);
            }
            return;
        }
    }

    // ===================== Events =====================
    @EventHandler
    public void onPing(PaperServerListPingEvent e) {
        e.setNumPlayers(e.getNumPlayers() + onlineBots());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(this, () -> {
            for (Bot b : bots.values()) if (b.online) tabAdd(b, p);
        }, 10L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        for (Bot b : bots.values()) b.seen.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder() instanceof BotHolder h)) return;
        ItemStack[] c = e.getInventory().getContents();
        for (int i = 0; i < 54; i++) h.bot.items[i] = i < c.length ? c[i] : null;
        save();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (h.bot.seen.contains(p.getUniqueId())) sendEquipment(h.bot, p);
        }
        msg(e.getPlayer(), "&aتم حفظ انفنتوري البوت &e" + h.bot.name);
    }

    // ===================== Commands =====================
    private void msg(CommandSender s, String text) {
        s.sendMessage(LEG.deserialize(text));
    }

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (a.length == 0) {
            msg(s, "&6/fp &7create | connect | disconnect | delete | connectall | disconnectall | inventory | command | msg | move");
            return true;
        }
        String sub = a[0].toLowerCase();
        Location at = (s instanceof Player pl) ? pl.getLocation() : null;

        switch (sub) {
            case "connectall" -> {
                startQueue(true, at);
                msg(s, "&aسيدخل لاعب كل 10 ثواني.");
                return true;
            }
            case "disconnectall" -> {
                startQueue(false, null);
                msg(s, "&aسيخرج لاعب كل 10 ثواني.");
                return true;
            }
        }

        if (a.length < 2) { msg(s, "&cاكتب اسم البوت."); return true; }
        String name = a[1];

        if (sub.equals("create")) {
            if (!NAME_RE.matcher(name).matches()) { msg(s, "&cالاسم يجب ان يكون 3-16 حرف انجليزي/ارقام/_"); return true; }
            if (get(name) != null) { msg(s, "&cالبوت موجود مسبقا."); return true; }
            bots.put(name.toLowerCase(), new Bot(name, UUID.randomUUID(), idCounter++));
            save();
            msg(s, "&aتم انشاء البوت &e" + name);
            return true;
        }

        Bot b = get(name);
        if (b == null) { msg(s, "&cالبوت غير موجود."); return true; }

        switch (sub) {
            case "connect" -> {
                if (b.online) { msg(s, "&cالبوت داخل السيرفر بالفعل."); return true; }
                connect(b, at);
                msg(s, "&aدخل البوت &e" + b.name);
            }
            case "disconnect" -> {
                if (!b.online) { msg(s, "&cالبوت غير متصل."); return true; }
                disconnect(b);
                msg(s, "&aخرج البوت &e" + b.name);
            }
            case "delete" -> {
                disconnect(b);
                bots.remove(b.name.toLowerCase());
                save();
                msg(s, "&aتم حذف البوت &e" + b.name + " &aنهائيا");
            }
            case "inventory" -> {
                if (!(s instanceof Player p)) { msg(s, "&cللاعبين فقط."); return true; }
                BotHolder h = new BotHolder(b);
                h.inv = Bukkit.createInventory(h, 54, Component.text("Bot: " + b.name));
                h.inv.setContents(b.items);
                p.openInventory(h.inv);
                msg(s, "&7الخانات: &e0 خوذة &7| &e1 صدرية &7| &e2 بنطلون &7| &e3 حذاء &7| &e4 اليد الثانية &7| &e5 اليد الرئيسية");
            }
            case "command" -> {
                if (a.length < 3) { msg(s, "&c/fp command <name> <command>"); return true; }
                String c = String.join(" ", Arrays.copyOfRange(a, 2, a.length)).replace("%bot%", b.name);
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), c);
                msg(s, "&aتم تنفيذ: &e/" + c);
            }
            case "msg" -> {
                if (!b.online) { msg(s, "&cالبوت غير متصل."); return true; }
                if (a.length < 3) { msg(s, "&c/fp msg <name> <text>"); return true; }
                String t = String.join(" ", Arrays.copyOfRange(a, 2, a.length));
                Bukkit.broadcast(Component.text("<" + b.name + "> ").append(LEG.deserialize(t)));
            }
            case "move" -> {
                if (!b.online) { msg(s, "&cالبوت غير متصل."); return true; }
                move(b);
                msg(s, "&aالبوت &e" + b.name + " &aيتحرك 6 خطوات.");
            }
            default -> msg(s, "&cأمر غير معروف.");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        List<String> out = new ArrayList<>();
        if (a.length == 1) {
            for (String x : SUBS) if (x.startsWith(a[0].toLowerCase())) out.add(x);
        } else if (a.length == 2 && !a[0].equalsIgnoreCase("create")
                && !a[0].equalsIgnoreCase("connectall") && !a[0].equalsIgnoreCase("disconnectall")) {
            for (Bot b : bots.values()) if (b.name.toLowerCase().startsWith(a[1].toLowerCase())) out.add(b.name);
        }
        return out;
    }
                                    }
