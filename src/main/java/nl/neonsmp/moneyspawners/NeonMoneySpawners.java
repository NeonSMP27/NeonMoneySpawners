package nl.neonsmp.moneyspawners;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.Chunk;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.world.ChunkLoadEvent;
import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.HashMap;
import java.util.Comparator;
import org.bukkit.block.Block;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.block.TileState;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.SpawnerSpawnEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

public final class NeonMoneySpawners extends JavaPlugin implements Listener {

    private Economy economy;

    private NamespacedKey itemTypeKey, itemMutationKey, crystalKey;
    private NamespacedKey managedKey, mobKey, ownerKey;
    private NamespacedKey balanceKey, lastKey, amountKey;
    private NamespacedKey mutationKey, guiKey, selectedKey;

    private static final int MAX_SPAWNERS = 10000;
    private long serverStartedAt;

    // PlaceholderAPI kan vanuit SimpleScore asynchroon worden aangeroepen.
    // Daarom worden alle Bukkit/spawnergegevens synchroon gecached.
    private final ConcurrentMap<UUID, String[]> placeholderCache = new ConcurrentHashMap<>();

    private static final String GUI_TITLE = "§8NeonSMP | Money Spawner";
    private static final String MENU_PREFIX = "§8NeonSMP | Spawners ";
    private final ConcurrentMap<UUID, Double> totalIncomeCache = new ConcurrentHashMap<>();
    private File registryFile;
    private YamlConfiguration registry;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        serverStartedAt = System.currentTimeMillis();

        itemTypeKey = key("money_spawner_item");
        itemMutationKey = key("spawner_mutation");
        crystalKey = key("mutation_crystal");

        managedKey = key("managed_money_spawner");
        mobKey = key("mob_type");
        ownerKey = key("owner_uuid");

        balanceKey = key("stored_balance");
        lastKey = key("last_accrual_ms");
        amountKey = key("spawner_amount");
        mutationKey = key("mutation");

        guiKey = key("gui_location");
        selectedKey = key("selected_location");

        if (!setupEconomy()) {
            getLogger().severe("Vault economy not found. Install Vault and an economy provider.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        registryFile = new File(getDataFolder(), "spawners.yml");
        if (!getDataFolder().exists()) getDataFolder().mkdirs();
        registry = YamlConfiguration.loadConfiguration(registryFile);

        getServer().getPluginManager().registerEvents(this, this);
        // Eenmalige/doorlopende migratie: alleen chunks die toch al geladen zijn.
        // Nieuwe chunks worden bij ChunkLoadEvent automatisch gecontroleerd.

        for (World world : Bukkit.getWorlds()) {
            for (Chunk chunk : world.getLoadedChunks()) registerChunkSpawners(chunk);
        }
        saveRegistry();

        // Lees spawnergegevens alleen op de hoofdthread; SimpleScore leest daarna de cache.
        Bukkit.getScheduler().runTaskTimer(this, this::refreshPlaceholderCache, 1L, 20L);

        if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null) {
            new NeonExpansion().register();
            getLogger().info("PlaceholderAPI expansion registered.");
        } else {
            getLogger().warning("PlaceholderAPI not found.");
        }

        getLogger().info("NeonMoneySpawners enabled. Max stack: " + MAX_SPAWNERS);
    }

    private NamespacedKey key(String value) {
        return new NamespacedKey(this, value);
    }

    private boolean setupEconomy() {
        if (Bukkit.getPluginManager().getPlugin("Vault") == null) {
            return false;
        }

        RegisteredServiceProvider<Economy> rsp =
                Bukkit.getServicesManager().getRegistration(Economy.class);

        if (rsp == null) {
            return false;
        }

        economy = rsp.getProvider();
        return economy != null;
    }

    @Override
    public boolean onCommand(
            CommandSender sender,
            Command command,
            String label,
            String[] args
    ) {

        if (args.length >= 1 && args[0].equalsIgnoreCase("menu")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(color("&cOnly players can use this command."));
                return true;
            }
            if (!player.hasPermission("neonmoneyspawners.use")) {
                player.sendMessage(color("&cYou do not have permission."));
                return true;
            }
            openSpawnerMenu(player, args.length >= 2 ? Math.max(0, parsePage(args[1])) : 0);
            return true;
        }

        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {

            if (!sender.hasPermission("neonmoneyspawners.admin.reload")) {
                sender.sendMessage(color("&cYou do not have permission."));
                return true;
            }

            reloadConfig();
            sender.sendMessage(color("&aNeonMoneySpawners configuration reloaded."));
            return true;
        }

        if (args.length >= 3 && args[0].equalsIgnoreCase("give")) {

            if (!sender.hasPermission("neonmoneyspawners.admin.give")) {
                sender.sendMessage(color("&cYou do not have permission."));
                return true;
            }

            Player target = Bukkit.getPlayerExact(args[1]);

            if (target == null) {
                sender.sendMessage(color("&cPlayer is not online."));
                return true;
            }

            EntityType type;

            try {
                type = EntityType.valueOf(args[2].toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                sender.sendMessage(color("&cUnknown spawner type."));
                return true;
            }

            if (!getConfig().isConfigurationSection("spawners")
                    || !getConfig().getConfigurationSection("spawners").contains(type.name())) {
                sender.sendMessage(color("&cThis spawner type is not configured."));
                return true;
            }

            int amount = parseAmount(args, 3, 1, 64, sender);

            if (amount < 1) {
                return true;
            }

            giveItem(target, createSpawnerItem(type, amount, null));

            sender.sendMessage(color(
                    "&aGiven " + amount + " " + pretty(type.name())
                            + " money spawner(s) to " + target.getName() + "."
            ));

            return true;
        }

        if (args.length >= 4
                && args[0].equalsIgnoreCase("crystal")
                && args[1].equalsIgnoreCase("give")) {

            if (!sender.hasPermission("neonmoneyspawners.admin.crystal")) {
                sender.sendMessage(color("&cYou do not have permission."));
                return true;
            }

            Player target = Bukkit.getPlayerExact(args[2]);

            if (target == null) {
                sender.sendMessage(color("&cPlayer is not online."));
                return true;
            }

            String mutation = args[3].toUpperCase(Locale.ROOT);

            if (!getConfig().isConfigurationSection("mutations")
                    || !getConfig().getConfigurationSection("mutations").contains(mutation)) {
                sender.sendMessage(color("&cUnknown mutation: " + mutation));
                return true;
            }

            int amount = parseAmount(args, 4, 1, 64, sender);

            if (amount < 1) {
                return true;
            }

            giveItem(target, createCrystal(mutation, amount));

            sender.sendMessage(color(
                    "&aGiven " + amount + " " + pretty(mutation)
                            + " Crystal(s) to " + target.getName() + "."
            ));

            return true;
        }

        sender.sendMessage(color("&e/nms give <player> <mob> [amount]"));
        sender.sendMessage(color("&e/nms crystal give <player> <mutation> [amount]"));
        sender.sendMessage(color("&e/nms menu"));
        sender.sendMessage(color("&e/nms reload"));

        return true;
    }

    private int parseAmount(
            String[] args,
            int index,
            int min,
            int max,
            CommandSender sender
    ) {
        if (args.length <= index) {
            return 1;
        }

        try {
            return Math.max(min, Math.min(max, Integer.parseInt(args[index])));
        } catch (NumberFormatException ex) {
            sender.sendMessage(color("&cAmount must be a number."));
            return -1;
        }
    }

    private void giveItem(Player player, ItemStack item) {
        for (ItemStack leftover : player.getInventory().addItem(item).values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), leftover);
        }
    }

    private ItemStack createSpawnerItem(
            EntityType type,
            int amount,
            String mutation
    ) {
        ItemStack item = new ItemStack(
                Material.SPAWNER,
                Math.max(1, Math.min(64, amount))
        );

        ItemMeta meta = item.getItemMeta();

        meta.setDisplayName(color("&b" + pretty(type.name()) + " Money Spawner"));

        List<String> lore = new ArrayList<>();
        lore.add(color("&7Generates money only."));
        lore.add(color("&7No mobs, drops or XP."));

        if (mutation != null) {
            lore.add(color("&dMutation: " + pretty(mutation)));
        }

        lore.add(color("&ePlace to activate."));
        lore.add(color("&eRight-click a same-type spawner to merge."));

        meta.setLore(lore);

        meta.getPersistentDataContainer().set(
                itemTypeKey,
                PersistentDataType.STRING,
                type.name()
        );

        if (mutation != null) {
            meta.getPersistentDataContainer().set(
                    itemMutationKey,
                    PersistentDataType.STRING,
                    mutation
            );
        }

        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createCrystal(String mutation, int amount) {

        Material material = Material.matchMaterial(
                getConfig().getString(
                        "mutations." + mutation + ".material",
                        "AMETHYST_SHARD"
                )
        );

        if (material == null) {
            material = Material.AMETHYST_SHARD;
        }

        ItemStack item = new ItemStack(
                material,
                Math.max(1, Math.min(64, amount))
        );

        ItemMeta meta = item.getItemMeta();

        String display = getConfig().getString(
                "mutations." + mutation + ".display",
                "&d" + pretty(mutation) + " Mutation Crystal"
        );

        meta.setDisplayName(color(display));

        List<String> lore = new ArrayList<>();
        lore.add(color("&7Apply this crystal to a money spawner."));
        lore.add(color("&7Multiplier: &f" + multiplier(mutation) + "x"));
        lore.add(color("&8NeonMoneySpawners crystal"));

        meta.setLore(lore);

        meta.getPersistentDataContainer().set(
                crystalKey,
                PersistentDataType.STRING,
                mutation
        );

        item.setItemMeta(meta);
        return item;
    }

    @EventHandler
    public void onPlace(BlockPlaceEvent event) {

        ItemStack hand = event.getItemInHand();

        if (hand.getType() != Material.SPAWNER || !hand.hasItemMeta()) {
            return;
        }

        PersistentDataContainer itemPdc =
                hand.getItemMeta().getPersistentDataContainer();

        String typeName = itemPdc.get(
                itemTypeKey,
                PersistentDataType.STRING
        );

        if (typeName == null) {
            return;
        }

        String mutation = itemPdc.get(
                itemMutationKey,
                PersistentDataType.STRING
        );

        Block block = event.getBlockPlaced();
        Player player = event.getPlayer();

        Bukkit.getScheduler().runTask(this, () -> {

            if (block.getType() != Material.SPAWNER
                    || !(block.getState() instanceof CreatureSpawner spawner)) {
                return;
            }

            try {
                spawner.setSpawnedType(EntityType.valueOf(typeName));
            } catch (IllegalArgumentException ex) {
                return;
            }

            PersistentDataContainer pdc = spawner.getPersistentDataContainer();

            pdc.set(managedKey, PersistentDataType.BYTE, (byte) 1);
            pdc.set(mobKey, PersistentDataType.STRING, typeName);
            pdc.set(ownerKey, PersistentDataType.STRING, player.getUniqueId().toString());
            pdc.set(balanceKey, PersistentDataType.DOUBLE, 0.0);
            pdc.set(lastKey, PersistentDataType.LONG, System.currentTimeMillis());
            pdc.set(amountKey, PersistentDataType.INTEGER, 1);

            if (mutation != null) {
                pdc.set(mutationKey, PersistentDataType.STRING, mutation);
            }

            spawner.update(true, false);
            syncRegistry(spawner);

            player.sendMessage(color(
                    "&aPlaced " + pretty(typeName)
                            + " Money Spawner. &7Right-click to view or merge."
            ));
        });
    }

    @EventHandler
    public void onSpawnerSpawn(SpawnerSpawnEvent event) {
        if (isManaged(event.getSpawner())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {

        if (event.getHand() != EquipmentSlot.HAND
                || event.getAction() != Action.RIGHT_CLICK_BLOCK
                || event.getClickedBlock() == null) {
            return;
        }

        if (!(event.getClickedBlock().getState() instanceof CreatureSpawner spawner)
                || !isManaged(spawner)) {
            return;
        }

        Player player = event.getPlayer();
        ItemStack hand = player.getInventory().getItemInMainHand();

        if (hand.hasItemMeta()) {

            PersistentDataContainer itemPdc =
                    hand.getItemMeta().getPersistentDataContainer();

            String crystal = itemPdc.get(
                    crystalKey,
                    PersistentDataType.STRING
            );

            if (crystal != null
                    && getConfig().isConfigurationSection("mutations." + crystal)) {

                event.setCancelled(true);

                if (!player.hasPermission("neonmoneyspawners.crystal.use")) {
                    player.sendMessage(color(
                            "&cYou do not have permission to use Mutation Crystals."
                    ));
                    return;
                }

                applyCrystal(player, spawner, hand, crystal);
                return;
            }

            String mergeType = itemPdc.get(
                    itemTypeKey,
                    PersistentDataType.STRING
            );

            if (mergeType != null) {

                event.setCancelled(true);

                if (!player.hasPermission("neonmoneyspawners.merge")) {
                    player.sendMessage(color(
                            "&cYou do not have permission to merge spawners."
                    ));
                    return;
                }

                mergeSpawner(player, spawner, hand, mergeType);
                return;
            }
        }

        event.setCancelled(true);

        UUID owner = owner(spawner);

        if (!player.hasPermission("neonmoneyspawners.use")) {
            player.sendMessage(color(
                    "&cYou do not have permission to use money spawners."
            ));
            return;
        }

        if (!canUse(player, owner)) {
            player.sendMessage(color("&cYou do not own this spawner."));
            return;
        }

        player.getPersistentDataContainer().set(
                selectedKey,
                PersistentDataType.STRING,
                locationId(spawner)
        );

        openGui(player, spawner);
    }

    private void applyCrystal(
            Player player,
            CreatureSpawner spawner,
            ItemStack hand,
            String crystal
    ) {

        if (!canUse(player, owner(spawner))) {
            player.sendMessage(color("&cYou do not own this spawner."));
            return;
        }

        PersistentDataContainer pdc = spawner.getPersistentDataContainer();

        String oldMutation = pdc.get(
                mutationKey,
                PersistentDataType.STRING
        );

        if (crystal.equalsIgnoreCase(oldMutation == null ? "" : oldMutation)) {
            player.sendMessage(color("&cThis spawner already has this mutation."));
            return;
        }

        if (oldMutation != null) {
            giveItem(player, createCrystal(oldMutation, 1));
        }

        pdc.set(mutationKey, PersistentDataType.STRING, crystal);

        spawner.update(true, false);
        syncRegistry(spawner);

        consumeOne(player, hand);

        player.sendMessage(color(
                "&aMutation applied: &d" + pretty(crystal)
                        + " &7(" + multiplier(crystal) + "x)"
        ));
    }

    private void mergeSpawner(
            Player player,
            CreatureSpawner spawner,
            ItemStack hand,
            String type
    ) {

        if (!canUse(player, owner(spawner))) {
            player.sendMessage(color("&cYou do not own this spawner."));
            return;
        }

        String currentType = spawner.getPersistentDataContainer().get(
                mobKey,
                PersistentDataType.STRING
        );

        if (currentType == null || !currentType.equalsIgnoreCase(type)) {
            player.sendMessage(color(
                    "&cYou can only merge the same spawner type."
            ));
            return;
        }

        String itemMutation = hand.getItemMeta()
                .getPersistentDataContainer()
                .get(itemMutationKey, PersistentDataType.STRING);

        String blockMutation = spawner.getPersistentDataContainer().get(
                mutationKey,
                PersistentDataType.STRING
        );

        if (itemMutation == null ? blockMutation != null
                : !itemMutation.equals(blockMutation)) {

            player.sendMessage(color(
                    "&cSpawner mutations must match to merge."
            ));
            return;
        }

        int current = spawner.getPersistentDataContainer().getOrDefault(
                amountKey,
                PersistentDataType.INTEGER,
                1
        );

        int add = hand.getAmount();

        if (current + add > MAX_SPAWNERS) {
            player.sendMessage(color(
                    "&cMaximum is " + MAX_SPAWNERS
                            + " spawners per block. You can add "
                            + (MAX_SPAWNERS - current) + " more."
            ));
            return;
        }

        accrue(spawner);

        spawner.getPersistentDataContainer().set(
                amountKey,
                PersistentDataType.INTEGER,
                current + add
        );

        spawner.update(true, false);
        syncRegistry(spawner);

        player.getInventory().setItemInMainHand(null);

        player.sendMessage(color(
                "&aMerged " + add + " spawner(s). Total: &e"
                        + (current + add) + "/" + MAX_SPAWNERS
        ));
    }

    private void consumeOne(Player player, ItemStack hand) {
        if (hand.getAmount() <= 1) {
            player.getInventory().setItemInMainHand(null);
        } else {
            hand.setAmount(hand.getAmount() - 1);
        }
    }

    @EventHandler
    public void onBreak(BlockBreakEvent event) {

        if (!(event.getBlock().getState() instanceof CreatureSpawner spawner)
                || !isManaged(spawner)) {
            return;
        }

        Player player = event.getPlayer();

        if (!player.hasPermission("neonmoneyspawners.use")
                || !canUse(player, owner(spawner))) {

            event.setCancelled(true);
            player.sendMessage(color("&cYou do not own this spawner."));
            return;
        }

        accrue(spawner);
        removeRegistry(locationId(spawner));

        event.setDropItems(false);
        event.setExpToDrop(0);

        String type = spawner.getPersistentDataContainer().get(
                mobKey,
                PersistentDataType.STRING
        );

        String mutation = spawner.getPersistentDataContainer().get(
                mutationKey,
                PersistentDataType.STRING
        );

        int amount = spawner.getPersistentDataContainer().getOrDefault(
                amountKey,
                PersistentDataType.INTEGER,
                1
        );

        EntityType entityType;

        try {
            entityType = EntityType.valueOf(type == null ? "ZOMBIE" : type);
        } catch (IllegalArgumentException ex) {
            entityType = EntityType.ZOMBIE;
        }

        int remaining = amount;

        while (remaining > 0) {
            int stack = Math.min(64, remaining);

            event.getBlock().getWorld().dropItemNaturally(
                    event.getBlock().getLocation().add(.5, .5, .5),
                    createSpawnerItem(entityType, stack, null)
            );

            remaining -= stack;
        }

        if (mutation != null) {
            giveItem(player, createCrystal(mutation, 1));
        }
    }

    private void openGui(Player player, CreatureSpawner spawner) {

        accrue(spawner);
        spawner.update(true, false);

        String type = spawner.getPersistentDataContainer().get(
                mobKey,
                PersistentDataType.STRING
        );

        String mutation = spawner.getPersistentDataContainer().get(
                mutationKey,
                PersistentDataType.STRING
        );

        double bal = balance(spawner);
        double rate = incomePerSecond(spawner);

        int amount = spawner.getPersistentDataContainer().getOrDefault(
                amountKey,
                PersistentDataType.INTEGER,
                1
        );

        Inventory inv = Bukkit.createInventory(null, 27, GUI_TITLE);

        ItemStack info = new ItemStack(Material.SPAWNER);
        ItemMeta im = info.getItemMeta();

        im.setDisplayName(color(
                "&b" + pretty(type == null ? "ZOMBIE" : type) + " Money Spawner"
        ));

        im.setLore(List.of(
                color("&7Amount: &f" + amount + "/" + MAX_SPAWNERS),
                color("&7Mutation: &d" + (mutation == null ? "None" : pretty(mutation))),
                color("&7Multiplier: &f" + (mutation == null ? "1.0" : multiplier(mutation)) + "x"),
                color("&7Income: &a$" + format(rate) + "/second"),
                color("&7Stored: &6$" + format(bal)),
                color("&7Owner: &f" + ownerName(spawner))
        ));

        info.setItemMeta(im);
        inv.setItem(11, info);

        ItemStack collect = new ItemStack(Material.EMERALD);
        ItemMeta cm = collect.getItemMeta();

        cm.setDisplayName(color("&aCollect money"));
        cm.setLore(List.of(
                color("&7Click to collect &a$" + format(bal))
        ));

        collect.setItemMeta(cm);
        inv.setItem(15, collect);

        player.getPersistentDataContainer().set(
                guiKey,
                PersistentDataType.STRING,
                locationId(spawner)
        );

        player.openInventory(inv);
    }

    private int parsePage(String value) {
        try { return Math.max(0, Integer.parseInt(value) - 1); }
        catch (NumberFormatException ex) { return 0; }
    }

    /** Registry-based overview: includes spawners in unloaded chunks without loading them. */
    private List<Map<String, Object>> getOwnedRegistrySpawners(UUID playerId) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (registry == null || registry.getConfigurationSection("spawners") == null) return result;
        for (String id : registry.getConfigurationSection("spawners").getKeys(false)) {
            String path = "spawners." + id;
            if (!playerId.toString().equals(registry.getString(path + ".owner"))) continue;
            Map<String, Object> entry = new HashMap<>();
            entry.put("id", id);
            entry.put("world", registry.getString(path + ".world", "Unknown"));
            entry.put("x", registry.getInt(path + ".x"));
            entry.put("y", registry.getInt(path + ".y"));
            entry.put("z", registry.getInt(path + ".z"));
            entry.put("type", registry.getString(path + ".type", "ZOMBIE"));
            entry.put("amount", registry.getInt(path + ".amount", 1));
            entry.put("mutation", registry.getString(path + ".mutation"));
            entry.put("income", registry.getDouble(path + ".income", 0.0));
            result.add(entry);
        }
        result.sort(Comparator.comparing(e -> String.valueOf(e.get("world")) + ":" + e.get("x") + ":" + e.get("y") + ":" + e.get("z")));
        return result;
    }

    private void openSpawnerMenu(Player player, int page) {
        List<Map<String, Object>> all = getOwnedRegistrySpawners(player.getUniqueId());
        int perPage = 45;
        int pages = Math.max(1, (all.size() + perPage - 1) / perPage);
        page = Math.min(page, pages - 1);
        Inventory inv = Bukkit.createInventory(null, 54, MENU_PREFIX + (page + 1) + "/" + pages);
        int start = page * perPage;
        for (int i = start; i < Math.min(all.size(), start + perPage); i++) {
            Map<String, Object> entry = all.get(i);
            String type = String.valueOf(entry.get("type"));
            String mutation = (String) entry.get("mutation");
            int amount = (Integer) entry.get("amount");
            ItemStack item = new ItemStack(Material.SPAWNER);
            ItemMeta meta = item.getItemMeta();
            meta.setDisplayName(color("&b" + pretty(type) + " &7x" + amount));
            meta.setLore(List.of(
                    color("&7Mutation: &d" + (mutation == null ? "None" : pretty(mutation))),
                    color("&7Income: &a$" + format((Double) entry.get("income")) + "/sec"),
                    color("&7Location: &f" + entry.get("world") + " " + entry.get("x") + ", " + entry.get("y") + ", " + entry.get("z")),
                    color("&eVisit this spawner to collect its money.")
            ));
            item.setItemMeta(meta);
            inv.setItem(i - start, item);
        }
        if (page > 0) {
            ItemStack prev = new ItemStack(Material.ARROW);
            ItemMeta m = prev.getItemMeta(); m.setDisplayName(color("&ePrevious page")); prev.setItemMeta(m);
            inv.setItem(45, prev);
        }
        ItemStack summary = new ItemStack(Material.BOOK);
        ItemMeta sm = summary.getItemMeta();
        sm.setDisplayName(color("&bYour Money Spawners"));
        double total = all.stream().mapToDouble(e -> (Double) e.get("income")).sum();
        sm.setLore(List.of(color("&7Registered spawners: &f" + all.size()),
                color("&7Total income: &a$" + format(total) + "/sec"),
                color("&7Unloaded chunks are included.")));
        summary.setItemMeta(sm); inv.setItem(49, summary);
        if (page + 1 < pages) {
            ItemStack next = new ItemStack(Material.ARROW);
            ItemMeta m = next.getItemMeta(); m.setDisplayName(color("&eNext page")); next.setItemMeta(m);
            inv.setItem(53, next);
        }
        player.openInventory(inv);
    }

    private void syncRegistry(CreatureSpawner spawner) {
        if (registry == null || !isManaged(spawner)) return;
        String id = locationId(spawner);
        String path = "spawners." + id;
        UUID ownerId = owner(spawner);
        if (ownerId == null) return;
        PersistentDataContainer pdc = spawner.getPersistentDataContainer();
        String type = pdc.getOrDefault(mobKey, PersistentDataType.STRING, "ZOMBIE");
        String mutation = pdc.get(mutationKey, PersistentDataType.STRING);
        int amount = pdc.getOrDefault(amountKey, PersistentDataType.INTEGER, 1);
        registry.set(path + ".owner", ownerId.toString());
        registry.set(path + ".world", spawner.getWorld().getName());
        registry.set(path + ".x", spawner.getX());
        registry.set(path + ".y", spawner.getY());
        registry.set(path + ".z", spawner.getZ());
        registry.set(path + ".type", type);
        registry.set(path + ".amount", amount);
        registry.set(path + ".mutation", mutation);
        registry.set(path + ".income", incomePerSecond(spawner));
        saveRegistry();
    }

    private void removeRegistry(String id) {
        if (registry == null) return;
        registry.set("spawners." + id, null);
        saveRegistry();
    }

    private void saveRegistry() {
        if (registry == null || registryFile == null) return;
        try { registry.save(registryFile); }
        catch (IOException ex) { getLogger().severe("Could not save spawners.yml: " + ex.getMessage()); }
    }

    private void registerChunkSpawners(Chunk chunk) {
        for (org.bukkit.block.BlockState state : chunk.getTileEntities()) {
            if (state instanceof CreatureSpawner spawner && isManaged(spawner)) syncRegistry(spawner);
        }
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        registerChunkSpawners(event.getChunk());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onGuiClick(InventoryClickEvent event) {

        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }

        String title = event.getView().getTitle();
        if (title.startsWith(MENU_PREFIX)) {
            event.setCancelled(true);
            if (event.getClickedInventory() != event.getView().getTopInventory()) return;
            int page = 0;
            try { String[] parts = title.substring(MENU_PREFIX.length()).split("/"); page = Integer.parseInt(parts[0]) - 1; }
            catch (Exception ignored) { }
            if (event.getRawSlot() == 45 && page > 0) openSpawnerMenu(player, page - 1);
            if (event.getRawSlot() == 53) openSpawnerMenu(player, page + 1);
            return;
        }

        // Herken de echte Money Spawner-GUI aan de titel.
        if (!GUI_TITLE.equals(event.getView().getTitle())) {
            return;
        }

        String id = player.getPersistentDataContainer().get(
                guiKey,
                PersistentDataType.STRING
        );

        if (id == null) {
            event.setCancelled(true);
            return;
        }

        // Blokkeert klikken, shift-click, hotbar-wisselen en verplaatsen.
        event.setCancelled(true);

        // Alleen normaal klikken op de emerald in de bovenste GUI werkt.
        if (event.getClickedInventory() != event.getView().getTopInventory()
                || event.getRawSlot() != 15
                || event.getClick().isKeyboardClick()
                || event.getClick().isShiftClick()
                || event.getClick().isRightClick()) {
            return;
        }

        Block block = findBlock(id);

        if (block == null
                || !(block.getState() instanceof CreatureSpawner spawner)
                || !isManaged(spawner)) {

            player.closeInventory();
            return;
        }

        if (!player.hasPermission("neonmoneyspawners.collect")) {
            player.sendMessage(color(
                    "&cYou do not have permission to collect spawner money."
            ));
            return;
        }

        if (!canUse(player, owner(spawner))) {
            player.closeInventory();
            return;
        }

        accrue(spawner);

        double amount = balance(spawner);

        if (amount <= 0) {
            player.sendMessage(color("&cNo money stored yet."));
            return;
        }

        var response = economy.depositPlayer((OfflinePlayer) player, amount);

        if (!response.transactionSuccess()) {
            player.sendMessage(color(
                    "&cPayment failed: " + response.errorMessage
            ));
            return;
        }

        spawner.getPersistentDataContainer().set(
                balanceKey,
                PersistentDataType.DOUBLE,
                0.0
        );

        spawner.update(true, false);
        syncRegistry(spawner);

        player.sendMessage(color("&aCollected $" + format(amount) + "!"));

        openGui(player, spawner);
    }

    // Blokkeert iedere sleepactie in de Money Spawner-GUI.
    // Herkenning via de GUI-titel voorkomt afhankelijkheid van speler-PDC.
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onGuiDrag(InventoryDragEvent event) {

        if (!GUI_TITLE.equals(event.getView().getTitle())
                && !event.getView().getTitle().startsWith(MENU_PREFIX)) {
            return;
        }

        event.setCancelled(true);
    }

    @EventHandler
    public void onGuiClose(InventoryCloseEvent event) {
        if (event.getPlayer() instanceof Player player) {
            player.getPersistentDataContainer().remove(guiKey);
        }
    }

    private void accrue(CreatureSpawner spawner) {

        PersistentDataContainer pdc = spawner.getPersistentDataContainer();

        long now = System.currentTimeMillis();

        long last = pdc.getOrDefault(
                lastKey,
                PersistentDataType.LONG,
                now
        );

        double bal = pdc.getOrDefault(
                balanceKey,
                PersistentDataType.DOUBLE,
                0.0
        );

        long accrualStart = last;

        if (!getConfig().getBoolean("offline.enabled", true)) {
            accrualStart = Math.max(last, serverStartedAt);
        }

        long elapsedMillis = Math.max(0L, now - accrualStart);

        double maxHours = getConfig().getDouble(
                "offline.max-hours",
                24.0
        );

        if (maxHours > 0) {
            elapsedMillis = Math.min(
                    elapsedMillis,
                    (long) (maxHours * 3_600_000L)
            );
        }

        if (elapsedMillis > 0) {
            bal += incomePerSecond(spawner) * (elapsedMillis / 1000.0);
        }

        pdc.set(balanceKey, PersistentDataType.DOUBLE, bal);
        pdc.set(lastKey, PersistentDataType.LONG, now);
    }

    private double incomePerSecond(CreatureSpawner spawner) {

        String type = spawner.getPersistentDataContainer().get(
                mobKey,
                PersistentDataType.STRING
        );

        if (type == null) {
            return 0;
        }

        int amount = spawner.getPersistentDataContainer().getOrDefault(
                amountKey,
                PersistentDataType.INTEGER,
                1
        );

        String mutation = spawner.getPersistentDataContainer().get(
                mutationKey,
                PersistentDataType.STRING
        );

        return getConfig().getDouble("spawners." + type, 0.0)
                * amount
                * (mutation == null ? 1.0 : multiplier(mutation));
    }

    private double multiplier(String mutation) {
        return getConfig().getDouble(
                "mutations." + mutation + ".multiplier",
                1.0
        );
    }

    private boolean isManaged(TileState state) {
        return state.getPersistentDataContainer().has(
                managedKey,
                PersistentDataType.BYTE
        );
    }

    private UUID owner(TileState state) {

        String value = state.getPersistentDataContainer().get(
                ownerKey,
                PersistentDataType.STRING
        );

        try {
            return value == null ? null : UUID.fromString(value);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private boolean canUse(Player player, UUID owner) {
        return player.hasPermission("neonmoneyspawners.admin.bypass")
                || (owner != null && owner.equals(player.getUniqueId()));
    }

    private double balance(TileState state) {
        return state.getPersistentDataContainer().getOrDefault(
                balanceKey,
                PersistentDataType.DOUBLE,
                0.0
        );
    }

    private String ownerName(TileState state) {

        UUID id = owner(state);

        if (id == null) {
            return "Unknown";
        }

        String name = Bukkit.getOfflinePlayer(id).getName();

        return name == null ? "Unknown" : name;
    }

    private String locationId(TileState state) {

        var l = state.getLocation();

        return l.getWorld().getName()
                + ";" + l.getBlockX()
                + ";" + l.getBlockY()
                + ";" + l.getBlockZ();
    }

    private Block findBlock(String id) {

        String[] p = id.split(";", 4);

        if (p.length != 4) {
            return null;
        }

        World world = Bukkit.getWorld(p[0]);

        if (world == null) {
            return null;
        }

        try {

            int x = Integer.parseInt(p[1]);
            int y = Integer.parseInt(p[2]);
            int z = Integer.parseInt(p[3]);

            if (!world.isChunkLoaded(x >> 4, z >> 4)) {
                return null;
            }

            return world.getBlockAt(x, y, z);

        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private String pretty(String value) {

        String[] parts = value.toLowerCase(Locale.ROOT).split("_");
        StringBuilder out = new StringBuilder();

        for (String part : parts) {

            if (!out.isEmpty()) {
                out.append(' ');
            }

            out.append(Character.toUpperCase(part.charAt(0)))
                    .append(part.substring(1));
        }

        return out.toString();
    }

    private String color(String text) {
        return ChatColor.translateAlternateColorCodes(
                '&',
                text == null ? "" : text
        );
    }

    private String format(double value) {
        return String.format(Locale.US, "%,.2f", value);
    }

    /**
     * Wordt uitsluitend op de server-hoofdthread uitgevoerd.
     * Hier mogen Bukkit-blocks en spawner-PDC veilig worden uitgelezen.
     */
    private void refreshPlaceholderCache() {
        for (Player online : Bukkit.getOnlinePlayers()) {
            UUID uuid = online.getUniqueId();
            double totalIncome = getOwnedRegistrySpawners(uuid).stream()
                    .mapToDouble(e -> (Double) e.get("income")).sum();
            totalIncomeCache.put(uuid, totalIncome);

            String id = online.getPersistentDataContainer().get(
                    selectedKey,
                    PersistentDataType.STRING
            );

            if (id == null) {
                placeholderCache.put(uuid, new String[]{
                        "-", "-", "None", "1.0", "0.00", "0.00", "Unknown"
                });
                continue;
            }

            Block block = findBlock(id);
            if (block == null
                    || block.getType() != Material.SPAWNER
                    || !(block.getState() instanceof CreatureSpawner spawner)
                    || !isManaged(spawner)) {
                placeholderCache.put(uuid, new String[]{
                        "-", "-", "None", "1.0", "0.00", "0.00", "Unknown"
                });
                continue;
            }

            String type = spawner.getPersistentDataContainer().get(
                    mobKey,
                    PersistentDataType.STRING
            );
            String mutation = spawner.getPersistentDataContainer().get(
                    mutationKey,
                    PersistentDataType.STRING
            );
            int amount = spawner.getPersistentDataContainer().getOrDefault(
                    amountKey,
                    PersistentDataType.INTEGER,
                    1
            );

            placeholderCache.put(uuid, new String[]{
                    type == null ? "-" : pretty(type),
                    String.valueOf(amount),
                    mutation == null ? "None" : pretty(mutation),
                    String.valueOf(mutation == null ? 1.0 : multiplier(mutation)),
                    format(incomePerSecond(spawner)),
                    format(balance(spawner)),
                    ownerName(spawner)
            });
        }

        // Verwijder spelers die inmiddels offline zijn.
        placeholderCache.keySet().removeIf(uuid -> Bukkit.getPlayer(uuid) == null);
    }

    private final class NeonExpansion extends PlaceholderExpansion {

        @Override
        public String getIdentifier() {
            return "neonspawners";
        }

        @Override
        public String getAuthor() {
            return "NeonSMP";
        }

        @Override
        public String getVersion() {
            return NeonMoneySpawners.this.getPluginMeta().getVersion();
        }

        @Override
        public boolean persist() {
            return true;
        }

        @Override
        public String onPlaceholderRequest(Player player, String params) {
            if (player == null || params == null) {
                return "";
            }

            // Geen Bukkit block-, world-, PDC- of config-aanroepen hier:
            // SimpleScore kan deze methode asynchroon uitvoeren.
            String[] values = placeholderCache.get(player.getUniqueId());
            if (values == null) {
                return "-";
            }

            return switch (params.toLowerCase(Locale.ROOT)) {
                case "type" -> values[0];
                case "amount" -> values[1];
                case "mutation" -> values[2];
                case "multiplier" -> values[3];
                case "income" -> format(totalIncomeCache.getOrDefault(player.getUniqueId(), 0.0));
                case "stored" -> values[5];
                case "owner" -> values[6];
                default -> null;
            };
        }
    }
}
