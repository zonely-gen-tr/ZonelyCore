package dev.zonely.whiteeffect.lottery;

import dev.zonely.whiteeffect.Core;
import dev.zonely.whiteeffect.database.Database;
import dev.zonely.whiteeffect.database.HikariDatabase;
import dev.zonely.whiteeffect.lang.LanguageManager;
import dev.zonely.whiteeffect.libraries.menu.MenuInventoryFactory;
import dev.zonely.whiteeffect.player.Profile;
import dev.zonely.whiteeffect.store.StoreDeliveryRepository;
import dev.zonely.whiteeffect.store.StorePurchaseService;
import dev.zonely.whiteeffect.store.StoreText;
import dev.zonely.whiteeffect.utils.MaterialResolver;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

public final class LotteryMenu implements CommandExecutor, Listener {
    private static final int PAGE_SIZE = 45;
    private static final int PREVIOUS = 45;
    private static final int BACK = 47;
    private static final int TICKETS = 48;
    private static final int CREDITS = 49;
    private static final int WINS = 50;
    private static final int NEXT = 53;
    private static final int STATUS = 22;
    private final Core plugin;
    private final LotteryPlayerRepository lottery;
    private final StoreDeliveryRepository servers;

    private LotteryMenu(Core plugin) {
        this.plugin = plugin;
        StorePurchaseService.Connections connections = () -> Database.getInstance().getConnection();
        this.lottery = new LotteryPlayerRepository(connections);
        this.servers = new StoreDeliveryRepository(connections);
    }

    public static void register(Core plugin) {
        PluginCommand command = plugin.getCommand("lottery");
        if (command == null) return;
        LotteryMenu menu = new LotteryMenu(plugin);
        command.setExecutor(menu);
        Bukkit.getPluginManager().registerEvents(menu, plugin);
        LotteryWorker.register(plugin);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String alias, String[] args) {
        if (!(sender instanceof Player) || args.length != 0) return false;
        Player player = (Player) sender;
        if (!allowed(player)) return true;
        if (!(Database.getInstance() instanceof HikariDatabase) ||
                !plugin.getConfig().getBoolean("lottery.shared-database", false)) {
            player.sendMessage(text(player, "not-ready", "&cThe lottery is not available yet."));
            return true;
        }
        String token = plugin.getConfig().getString("web-token", "");
        String name = player.getName();
        Holder pending = new Holder(player);
        Inventory inventory = inventory(player, pending, text(player, "menu", "&eLottery"));
        status(inventory, player, "loading", "&7Loading…", "PAPER");
        player.openInventory(inventory);
        query(player, pending, () -> {
            if (servers.resolveServer(token) <= 0) throw new LotteryPlayerRepository.Rejected("not-ready");
            return new Session(lottery.account(name), lottery.servers());
        }, this::home);
        return true;
    }

    private boolean allowed(Player player) {
        if (!plugin.getConfig().getBoolean("modules.lottery", false)) {
            player.sendMessage(text(player, "disabled", "&cThe lottery is disabled."));
            return false;
        }
        if (plugin.getAuthManager() != null ? !plugin.getAuthManager().isAuthenticated(player) : !Bukkit.getOnlineMode()) {
            player.sendMessage(text(player, "login", "&cSign in to use the lottery."));
            return false;
        }
        return true;
    }

    private void home(Player player, Session session) {
        List<Choice> items = new ArrayList<>();
        items.add(serverChoice(player, session, 0, text(player, "all-servers", "&eAll servers")));
        for (LotteryPlayerRepository.Server server : session.servers) {
            items.add(serverChoice(player, session, server.id, "&e" + plain(server.name)));
        }
        show(player, session, text(player, "menu", "&eLottery"), items, 0, Player::closeInventory);
    }

    private Choice serverChoice(Player player, Session session, int id, String name) {
        return new Choice("COMPASS", name, null, p -> browse(p, session, id, name),
                "", action(player, "open-server", "&eClick to view lotteries."));
    }

    private void browse(Player player, Session session, int server, String title) {
        Consumer<Player> back = p -> home(p, session);
        Holder pending = placeholder(player, session, title, back);
        query(player, pending, () -> lottery.rounds(server, Instant.now().getEpochSecond()), (p, rounds) -> {
            List<Choice> items = new ArrayList<>();
            for (LotteryPlayerRepository.Round round : rounds) {
                List<String> lore = details(p, round);
                lore.add("");
                lore.add(action(p, "open-list", "&eClick to view details."));
                items.add(new Choice("CHEST", "&6" + plain(round.title), null,
                        viewer -> choose(viewer, session, server, title, round), lore.toArray(new String[0])));
            }
            show(p, session, title, items, 0, back);
        });
    }

    private void choose(Player player, Session session, int server, String serverTitle, LotteryPlayerRepository.Round round) {
        Consumer<Player> back = p -> browse(p, session, server, serverTitle);
        Holder holder = new Holder(player);
        Inventory inventory = inventory(player, holder, "&6" + plain(round.title));
        List<String> lore = details(player, round);
        for (String prize : round.prizes) lore.add(text(player, "prize-label", "&7Prize") + " &a" + plain(prize));
        put(inventory, 13, new Choice("CHEST", "&6" + plain(round.title), null, null, lore.toArray(new String[0])));
        if (round.free) put(inventory, 29, new Choice("PAPER", text(player, "free", "&aFree ticket"), null,
                p -> confirm(p, session, server, serverTitle, round, false), "", action(player, "review", "&eClick to continue.")));
        if (round.paid) put(inventory, round.free ? 33 : 31, new Choice("GOLD_INGOT", text(player, "paid", "&6Paid ticket"), null,
                p -> confirm(p, session, server, serverTitle, round, true), "",
                price(player, round.price), action(player, "review", "&eClick to continue.")));
        if (!round.paid && !round.free) status(inventory, player, "closed", "&cTicket sales are closed.", "BARRIER");
        footer(player, holder, session, back);
        player.openInventory(inventory);
    }

    private void confirm(Player player, Session session, int server, String serverTitle,
            LotteryPlayerRepository.Round round, boolean paid) {
        Consumer<Player> back = p -> choose(p, session, server, serverTitle, round);
        Holder holder = new Holder(player);
        Inventory inventory = inventory(player, holder, text(player, "confirm", "&eConfirm ticket"));
        UUID request = UUID.randomUUID();
        String amount = price(player, paid ? round.price : 0);
        put(inventory, 13, new Choice("PAPER", "&6" + plain(round.title), null, null, "", amount));
        put(inventory, STATUS, new Choice("EMERALD", text(player, "join", "&aJoin lottery"), null, p -> {
            holder.busy = true;
            put(inventory, STATUS, new Choice("PAPER", text(p, "loading", "&7Loading…"), null, null));
            String website = plugin.getConfig().getString("lottery.web-url", "");
            String name = p.getName();
            query(p, holder, () -> lottery.enter(request, name, round.id, server, paid, round.price, website), (viewer, receipt) -> {
                session.balance = receipt.balance;
                received(viewer, session, back, receipt.number);
            });
        }, "", amount, action(player, "confirm", "&eConfirm ticket")));
        footer(player, holder, session, back);
        player.openInventory(inventory);
    }

    private void received(Player player, Session session, Consumer<Player> back, long number) {
        Holder holder = new Holder(player);
        Inventory inventory = inventory(player, holder, text(player, "received", "&aTicket received"));
        put(inventory, STATUS, new Choice("SKULL_ITEM:3", "&a" + LotteryPlayerRepository.number(number),
                player.getName(), null, "", text(player, "received", "&aTicket received")));
        footer(player, holder, session, back);
        player.openInventory(inventory);
    }

    private void records(Player player, Session session, boolean wins, Consumer<Player> back) {
        String title = wins ? text(player, "winners", "&6My winnings") : text(player, "tickets", "&bMy tickets");
        Holder pending = placeholder(player, session, title, back);
        query(player, pending, () -> lottery.records(session.account, wins), (p, records) -> {
            List<Choice> items = new ArrayList<>();
            for (LotteryPlayerRepository.Record record : records) {
                String ticket = text(p, "ticket-label", "&7Ticket") + " &e" + LotteryPlayerRepository.number(record.number);
                String prize = text(p, "prize-label", "&7Prize") + " &a" + plain(record.prize);
                items.add(new Choice("SKULL_ITEM:3", "&e" + LotteryPlayerRepository.number(record.number), p.getName(), null,
                        "", "&6" + plain(record.title), ticket, date(p, record.time),
                        wins ? prize : text(p, record.paid ? "paid" : "free", record.paid ? "&6Paid ticket" : "&aFree ticket")));
            }
            show(p, session, title, items, 0, back);
        });
    }

    private List<String> details(Player player, LotteryPlayerRepository.Round round) {
        return new ArrayList<>(Arrays.asList("", date(player, round.endsAt),
                text(player, "winner-count", "&7Winners: &e{count}", "count", round.winners),
                text(player, "limit", "&7Tickets per player: &e{count}", "count", round.limit)));
    }

    private void show(Player player, Session session, String title, List<Choice> items, int page, Consumer<Player> back) {
        Holder holder = new Holder(player);
        Inventory inventory = inventory(player, holder, title);
        if (items.isEmpty()) status(inventory, player, "empty", "&7No records yet.", "PAPER");
        int offset = page * PAGE_SIZE;
        for (int at = offset; at < Math.min(offset + PAGE_SIZE, items.size()); at++) {
            put(inventory, at - offset, items.get(at));
        }
        footer(player, holder, session, back);
        if (page > 0) put(inventory, PREVIOUS, new Choice("ARROW", text(player, "previous", "&ePrevious"), null,
                p -> show(p, session, title, items, page - 1, back)));
        if (offset + PAGE_SIZE < items.size()) put(inventory, NEXT, new Choice("ARROW", text(player, "next", "&eNext"), null,
                p -> show(p, session, title, items, page + 1, back)));
        player.openInventory(inventory);
    }

    private Holder placeholder(Player player, Session session, String title, Consumer<Player> back) {
        Holder holder = new Holder(player);
        Inventory inventory = inventory(player, holder, title);
        status(inventory, player, "loading", "&7Loading…", "PAPER");
        footer(player, holder, session, back);
        player.openInventory(inventory);
        return holder;
    }

    private void footer(Player player, Holder holder, Session session, Consumer<Player> back) {
        Inventory inventory = holder.inventory;
        for (int slot = 45; slot < 54; slot++) put(inventory, slot, new Choice("STAINED_GLASS_PANE:15", " ", null, null));
        put(inventory, BACK, new Choice("ARROW", text(player, "back", "&eBack"), null, back));
        put(inventory, TICKETS, new Choice("PAPER", text(player, "tickets", "&bMy tickets"), null,
                p -> records(p, session, false, viewer -> home(viewer, session)), "", action(player, "open-list", "&eClick to view details.")));
        put(inventory, CREDITS, new Choice("DOUBLE_PLANT:0", LanguageManager.get(Profile.getProfile(player.getName()),
                "store.product-menu.credits.title", "&eMy Credits: &6{amount}", "amount", credits(player, session.balance)), null, null));
        put(inventory, WINS, new Choice("DIAMOND", text(player, "winners", "&6My winnings"), null,
                p -> records(p, session, true, viewer -> home(viewer, session)), "", action(player, "open-list", "&eClick to view details.")));
    }

    private Inventory inventory(Player player, Holder holder, String title) {
        return holder.inventory = MenuInventoryFactory.create(holder, 54, color(StoreText.title(title)));
    }

    private void status(Inventory inventory, Player player, String key, String fallback, String material) {
        put(inventory, STATUS, new Choice(material, text(player, key, fallback), null, null));
    }

    private <T> void query(Player player, Holder expected, Work<T> work, BiConsumer<Player, T> success) {
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                T result = work.run();
                complete(player, expected, p -> success.accept(p, result));
            } catch (LotteryPlayerRepository.Rejected rejected) {
                complete(player, expected, p -> fail(expected, p, rejected.key, "&cThe lottery could not complete this action."));
            } catch (Exception failure) {
                plugin.getLogger().warning("[Lottery] Data operation failed (" + failure.getClass().getSimpleName() + ").");
                complete(player, expected, p -> fail(expected, p, "feed-error", "&cThe lottery could not complete this action."));
            }
        });
    }

    private void fail(Holder holder, Player player, String key, String fallback) {
        Choice retry = holder.busy && "feed-error".equals(key) ? holder.confirmation : null;
        holder.busy = false;
        if (retry == null) status(holder.inventory, player, key, fallback, "BARRIER");
        else put(holder.inventory, STATUS, new Choice("REDSTONE", text(player, key, fallback), null,
                retry.action, "", action(player, "review", "&eClick to continue.")));
        player.sendMessage(text(player, key, fallback));
    }

    private void complete(Player player, Holder expected, Consumer<Player> finish) {
        if (!plugin.isEnabled()) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && player.getOpenInventory().getTopInventory().getHolder() == expected && allowed(player)) {
                finish.accept(player);
            }
        });
    }

    private void put(Inventory inventory, int slot, Choice choice) {
        Holder holder = (Holder) inventory.getHolder();
        if (choice.action == null) holder.actions.remove(slot);
        else holder.actions.put(slot, choice.action);
        if (slot == STATUS && choice.action != null) holder.confirmation = choice;
        ItemStack icon = MaterialResolver.createItemStack(choice.material);
        if (icon == null) icon = new ItemStack(Material.PAPER);
        ItemMeta meta = icon.getItemMeta();
        if (meta == null) return;
        meta.setDisplayName(color(StoreText.title(choice.name)));
        if (choice.skull != null && meta instanceof SkullMeta) ((SkullMeta) meta).setOwner(choice.skull);
        List<String> lines = new ArrayList<>();
        for (String line : choice.lore) lines.addAll(StoreText.lore(color(line), ChatColor.GRAY.toString(), 39));
        meta.setLore(lines);
        icon.setItemMeta(meta);
        inventory.setItem(slot, icon);
    }

    @EventHandler
    public void click(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof Holder)) return;
        event.setCancelled(true);
        int slot = event.getRawSlot();
        if (!(event.getWhoClicked() instanceof Player) || slot < 0 || slot >= top.getSize() ||
                !(event.isLeftClick() || event.isRightClick()) || event.isShiftClick()) return;
        Holder holder = (Holder) top.getHolder();
        Player player = (Player) event.getWhoClicked();
        if (!holder.owner.equals(player.getUniqueId()) || !holder.actions.containsKey(slot)) return;
        complete(player, holder, p -> {
            Consumer<Player> action = holder.actions.get(slot);
            if (!holder.busy && action != null) action.accept(p);
        });
    }

    @EventHandler
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) event.setCancelled(true);
    }

    private static String action(Player player, String key, String fallback) {
        return "&8➤ " + text(player, key, fallback);
    }

    private static String date(Player player, long timestamp) {
        DateTimeFormatter formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
                .withLocale(locale(player)).withZone(LotteryPlayerRepository.ZONE);
        return text(player, "date-label", "&7Date") + " &b" + formatter.format(Instant.ofEpochSecond(timestamp));
    }

    private static String price(Player player, long price) {
        return text(player, "price", "&7Price: &6{amount}", "amount", credits(player, BigDecimal.valueOf(price)));
    }

    private static String credits(Player player, BigDecimal value) {
        return NumberFormat.getNumberInstance(locale(player)).format(value);
    }

    private static Locale locale(Player player) {
        return Locale.forLanguageTag(LanguageManager.resolveProfileLocale(Profile.getProfile(player.getName())).replace('_', '-'));
    }

    private static String text(Player player, String key, String fallback, Object... placeholders) {
        return LanguageManager.get(Profile.getProfile(player.getName()), "lottery." + key, fallback, placeholders);
    }

    private static String color(String value) {
        return ChatColor.translateAlternateColorCodes('&', value);
    }

    private static String plain(String value) {
        return ChatColor.stripColor(StoreText.plain(value)).replaceAll("[\\p{Cntrl}§]", " ").replace("&", "＆");
    }

    @FunctionalInterface
    private interface Work<T> { T run() throws Exception; }

    private static final class Session {
        final long account;
        final List<LotteryPlayerRepository.Server> servers;
        BigDecimal balance;

        Session(LotteryPlayerRepository.Account account, List<LotteryPlayerRepository.Server> servers) {
            this.account = account.id;
            this.balance = account.balance;
            this.servers = Collections.unmodifiableList(servers);
        }
    }

    private static final class Choice {
        final String material;
        final String name;
        final String skull;
        final Consumer<Player> action;
        final String[] lore;

        Choice(String material, String name, String skull, Consumer<Player> action, String... lore) {
            this.material = material;
            this.name = name;
            this.skull = skull;
            this.action = action;
            this.lore = lore;
        }
    }

    private static final class Holder implements InventoryHolder {
        final UUID owner;
        final Map<Integer, Consumer<Player>> actions = new HashMap<>();
        Inventory inventory;
        Choice confirmation;
        boolean busy;

        Holder(Player player) { this.owner = player.getUniqueId(); }

        @Override
        public Inventory getInventory() { return inventory; }
    }
}
