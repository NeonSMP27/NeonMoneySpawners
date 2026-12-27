package nl.neonsmp.moneyspawners;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.block.Block;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.block.TileState;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.SpawnerSpawnEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public final class NeonMoneySpawners extends JavaPlugin implements Listener {
    private Economy economy;
    private NamespacedKey itemTypeKey, managedKey, mobKey, ownerKey, balanceKey, lastKey;
    private final String guiTag = "neonmoneyspawners_gui";

    @Override
    public void onEnable() {
        saveDefaultConfig();
        itemTypeKey = new NamespacedKey(this, "money_spawner_item");
        managedKey = new NamespacedKey(this, "managed_money_spawner");
        mobKey = new NamespacedKey(this, "mob_type");
        ownerKey = new NamespacedKey(this, "owner_uuid");
        balanceKey = new NamespacedKey(this, "stored_balance");
        lastKey = new NamespacedKey(this, "last_accrual_ms");
        if (!setupEconomy()) {
            getLogger().severe("Vault economy not found. Install Vault and an economy provider such as EssentialsX Economy.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("NeonMoneySpawners enabled. No mobs, items or XP are generated.");
    }

    private boolean setupEconomy() {
        if (getServer().getPluginManager().getPlugin("Vault") == null) return false;
        RegisteredServiceProvider<Economy> rsp = getServer().getServicesManager().getRegistration(Economy.class);
        if (rsp == null) return false;
        economy = rsp.getProvider();
        return economy != null;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("neonmoneyspawners.admin")) {
            send(sender, msg("no-permission"));
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            send(sender, msg("reloaded"));
            return true;
        }
        if (args.length >= 3 && args[0].equalsIgnoreCase("give")) {
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) { sender.sendMessage(color("&cPlayer is not online.")); return true; }
            EntityType type;
            try { type = EntityType.valueOf(args[2].toUpperCase(Locale.ROOT)); }
            catch (IllegalArgumentException ex) { send(sender, msg("unknown-mob").replace("%type%", args[2])); return true; }
            if (!getConfig().isConfigurationSection("spawners") || !getConfig().getConfigurationSection("spawners").contains(type.name())) {
                send(sender, msg("unknown-mob").replace("%type%", args[2])); return true;
            }
            int amount = 1;
            if (args.length >= 4) {
                try { amount = Math.max(1, Math.min(64, Integer.parseInt(args[3]))); }
                catch (NumberFormatException ex) { sender.sendMessage(color("&cAmount must be a number.")); return true; }
            }
            ItemStack item = createSpawnerItem(type, amount);
            target.getInventory().addItem(item).values().forEach(left -> target.getWorld().dropItemNaturally(target.getLocation(), left));
            send(sender, msg("given").replace("%amount%", String.valueOf(amount)).replace("%type%", pretty(type.name())).replace("%player%", target.getName()));
            send(target, msg("received").replace("%type%", pretty(type.name())));
            return true;
        }
        send(sender, msg("usage"));
        return true;
    }

    private ItemStack createSpawnerItem(EntityType type, int amount) {
        ItemStack item = new ItemStack(Material.SPAWNER, amount);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(color("&b" + pretty(type.name()) + " Money Spawner"));
        meta.setLore(List.of(color("&7Generates money only."), color("&7No mobs, drops or XP."), color("&ePlace to activate.")));
        meta.getPersistentDataContainer().set(itemTypeKey, PersistentDataType.STRING, type.name());
        item.setItemMeta(meta);
        return item;
    }

    @EventHandler
    public void onPlace(BlockPlaceEvent event) {
        ItemStack hand = event.getItemInHand();
        if (hand.getType() != Material.SPAWNER || !hand.hasItemMeta()) return;
        String typeName = hand.getItemMeta().getPersistentDataContainer().get(itemTypeKey, PersistentDataType.STRING);
        if (typeName == null) return;
        EntityType type;
        try { type = EntityType.valueOf(typeName); }
        catch (IllegalArgumentException ex) { event.setCancelled(true); return; }
        Block block = event.getBlockPlaced();
        Bukkit.getScheduler().runTask(this, () -> {
            if (block.getType() != Material.SPAWNER) return;
            if (!(block.getState() instanceof CreatureSpawner spawner)) return;
            spawner.setSpawnedType(type);
            PersistentDataContainer pdc = spawner.getPersistentDataContainer();
            pdc.set(managedKey, PersistentDataType.BYTE, (byte) 1);
            pdc.set(mobKey, PersistentDataType.STRING, type.name());
            pdc.set(ownerKey, PersistentDataType.STRING, event.getPlayer().getUniqueId().toString());
            pdc.set(balanceKey, PersistentDataType.DOUBLE, 0.0);
            pdc.set(lastKey, PersistentDataType.LONG, System.currentTimeMillis());
            spawner.update(true, false);
            send(event.getPlayer(), msg("placed").replace("%rate%", format(rate(type))));
        });
    }

    @EventHandler
    public void onSpawnerSpawn(SpawnerSpawnEvent event) {
        if (isManaged(event.getSpawner())) event.setCancelled(true);
    }

    @EventHandler
    public void onBreak(BlockBreakEvent event) {
        if (!(event.getBlock().getState() instanceof CreatureSpawner spawner) || !isManaged(spawner)) return;
        UUID owner = owner(spawner);
        if (!event.getPlayer().hasPermission("neonmoneyspawners.admin") && (owner == null || !owner.equals(event.getPlayer().getUniqueId()))) {
            event.setCancelled(true);
            send(event.getPlayer(), msg("not-owner"));
            return;
        }
        event.setDropItems(false);
        event.setExpToDrop(0);
        String typeName = spawner.getPersistentDataContainer().get(mobKey, PersistentDataType.STRING);
        EntityType type;
        try { type = EntityType.valueOf(typeName == null ? "ZOMBIE" : typeName); }
        catch (IllegalArgumentException ex) { type = EntityType.ZOMBIE; }
        ItemStack drop = createSpawnerItem(type, 1);
        event.getBlock().getWorld().dropItemNaturally(event.getBlock().getLocation().add(.5, .5, .5), drop);
    }

    @EventHandler
    public void onInteract(org.bukkit.event.player.PlayerInteractEvent event) {
        if (event.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) return;
        if (!(event.getClickedBlock().getState() instanceof CreatureSpawner spawner) || !isManaged(spawner)) return;
        event.setCancelled(true);
        Player player = event.getPlayer();
        UUID owner = owner(spawner);
        if (!player.hasPermission("neonmoneyspawners.admin") && (owner == null || !owner.equals(player.getUniqueId()))) {
            send(player, msg("not-owner")); return;
        }
        openGui(player, spawner);
    }

    private void openGui(Player player, CreatureSpawner spawner) {
        accrue(spawner);
        spawner.update(true, false);
        String type = spawner.getPersistentDataContainer().get(mobKey, PersistentDataType.STRING);
        double bal = balance(spawner);
        double r = rate(type == null ? EntityType.ZOMBIE : EntityType.valueOf(type));
        int size = getConfig().getInt("settings.gui-size", 27);
        Inventory inv = Bukkit.createInventory(null, Math.max(9, Math.min(54, (size / 9) * 9)), color(getConfig().getString("settings.gui-title", "&8NeonSMP | Money Spawner")));
        ItemStack info = new ItemStack(material("settings.info-material", Material.SPAWNER));
        ItemMeta im = info.getItemMeta();
        im.setDisplayName(replace(getConfig().getString("settings.info-name", "&b%type% Spawner"), type, bal, r, ownerName(spawner)));
        im.setLore(replaceLore(getConfig().getStringList("settings.info-lore"), type, bal, r, ownerName(spawner)));
        info.setItemMeta(im);
        inv.setItem(clampSlot(getConfig().getInt("settings.info-slot", 11), inv), info);
        ItemStack collect = new ItemStack(material("settings.collect-material", Material.EMERALD));
        ItemMeta cm = collect.getItemMeta();
        cm.setDisplayName(replace(getConfig().getString("settings.collect-name", "&aCollect money"), type, bal, r, ownerName(spawner)));
        cm.setLore(replaceLore(getConfig().getStringList("settings.collect-lore"), type, bal, r, ownerName(spawner)));
        collect.setItemMeta(cm);
        inv.setItem(clampSlot(getConfig().getInt("settings.collect-slot", 13), inv), collect);
        player.openInventory(inv);
        player.getPersistentDataContainer().set(new NamespacedKey(this, guiTag), PersistentDataType.STRING, locationId(spawner));
    }

    @EventHandler
    public void onGuiClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        String id = player.getPersistentDataContainer().get(new NamespacedKey(this, guiTag), PersistentDataType.STRING);
        if (id == null) return;
        event.setCancelled(true);
        if (event.getClickedInventory() == null || event.getClickedInventory() != event.getView().getTopInventory()) return;
        if (event.getRawSlot() != getConfig().getInt("settings.collect-slot", 13)) return;
        Block block = findBlock(id);
        if (block == null || !(block.getState() instanceof CreatureSpawner spawner) || !isManaged(spawner)) {
            player.closeInventory(); return;
        }
        UUID owner = owner(spawner);
        if (!player.hasPermission("neonmoneyspawners.admin") && (owner == null || !owner.equals(player.getUniqueId()))) {
            send(player, msg("not-owner")); player.closeInventory(); return;
        }
        accrue(spawner);
        double amount = balance(spawner);
        if (amount <= 0.0) { player.sendMessage(color("&cThis spawner has no money stored yet.")); return; }
        var response = economy.depositPlayer((OfflinePlayer) player, amount);
        if (!response.transactionSuccess()) { player.sendMessage(color("&cPayment failed: " + response.errorMessage)); return; }
        spawner.getPersistentDataContainer().set(balanceKey, PersistentDataType.DOUBLE, 0.0);
        spawner.update(true, false);
        send(player, msg("collected").replace("%amount%", format(amount)));
        openGui(player, spawner);
    }

    @EventHandler
    public void onGuiClose(InventoryCloseEvent event) {
        if (event.getPlayer() instanceof Player player) player.getPersistentDataContainer().remove(new NamespacedKey(this, guiTag));
    }

    private void accrue(CreatureSpawner spawner) {
        PersistentDataContainer pdc = spawner.getPersistentDataContainer();
        long now = System.currentTimeMillis();
        long last = pdc.getOrDefault(lastKey, PersistentDataType.LONG, now);
        double bal = pdc.getOrDefault(balanceKey, PersistentDataType.DOUBLE, 0.0);
        String type = pdc.get(mobKey, PersistentDataType.STRING);
        if (type != null && now > last) {
            double seconds = (now - last) / 1000.0;
            bal += rate(EntityType.valueOf(type)) * seconds;
            pdc.set(balanceKey, PersistentDataType.DOUBLE, bal);
        }
        pdc.set(lastKey, PersistentDataType.LONG, now);
    }

    private boolean isManaged(TileState state) {
        return state.getPersistentDataContainer().has(managedKey, PersistentDataType.BYTE);
    }
    private UUID owner(TileState state) {
        String value = state.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        try { return value == null ? null : UUID.fromString(value); } catch (IllegalArgumentException ex) { return null; }
    }
    private double balance(TileState state) { return state.getPersistentDataContainer().getOrDefault(balanceKey, PersistentDataType.DOUBLE, 0.0); }
    private double rate(EntityType type) { return rate(type.name()); }
    private double rate(String type) { return getConfig().getDouble("spawners." + type, 0.0); }
    private String ownerName(TileState state) { UUID id = owner(state); if (id == null) return "Unknown"; OfflinePlayer p = Bukkit.getOfflinePlayer(id); return p.getName() == null ? "Unknown" : p.getName(); }
    private String locationId(TileState state) { var l = state.getLocation(); return l.getWorld().getName() + ";" + l.getBlockX() + ";" + l.getBlockY() + ";" + l.getBlockZ(); }
    private Block findBlock(String id) {
        String[] p = id.split(";", 4); if (p.length != 4) return null;
        var world = Bukkit.getWorld(p[0]); if (world == null) return null;
        try { return world.getBlockAt(Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3])); } catch (NumberFormatException ex) { return null; }
    }
    private int clampSlot(int slot, Inventory inv) { return Math.max(0, Math.min(inv.getSize() - 1, slot)); }
    private Material material(String path, Material fallback) { Material m = Material.matchMaterial(getConfig().getString(path, fallback.name())); return m == null ? fallback : m; }
    private String replace(String s, String type, double bal, double r, String owner) { return color(s.replace("%type%", pretty(type)).replace("%balance%", format(bal)).replace("%rate%", format(r)).replace("%owner%", owner)); }
    private List<String> replaceLore(List<String> lines, String type, double bal, double r, String owner) { List<String> out = new ArrayList<>(); for (String line : lines) out.add(replace(line, type, bal, r, owner)); return out; }
    private String msg(String key) { return getConfig().getString("settings.messages.prefix", "&8[&bNeonSMP&8] ") + getConfig().getString("settings.messages." + key, "&c" + key); }
    private void send(CommandSender sender, String message) { sender.sendMessage(color(message)); }
    private String color(String s) { return ChatColor.translateAlternateColorCodes('&', s == null ? "" : s); }
    private String pretty(String s) { String[] parts = s.toLowerCase(Locale.ROOT).split("_"); StringBuilder b = new StringBuilder(); for (String p : parts) { if (!b.isEmpty()) b.append(' '); b.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1)); } return b.toString(); }
    private String format(double d) { return String.format(Locale.US, "%,.2f", d); }
}
