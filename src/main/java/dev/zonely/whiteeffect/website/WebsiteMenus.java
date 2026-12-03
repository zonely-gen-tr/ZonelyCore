package dev.zonely.whiteeffect.website;

import dev.zonely.whiteeffect.Core;
import dev.zonely.whiteeffect.database.Database;
import dev.zonely.whiteeffect.database.HikariDatabase;
import dev.zonely.whiteeffect.lang.LanguageManager;
import dev.zonely.whiteeffect.libraries.menu.MenuInventoryFactory;
import dev.zonely.whiteeffect.player.Profile;
import dev.zonely.whiteeffect.store.StoreText;
import dev.zonely.whiteeffect.utils.MaterialResolver;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class WebsiteMenus implements CommandExecutor, Listener {
    private static final String REVIEW_PERMISSION = "zonely.appeals.review";
    private static final int PAGE_SIZE = 45;
    private static final int LINES_PER_PAGE = 12;
    private static final int MAX_REASON_LENGTH = 240;
    private static final Pattern CONTROL_CODES = Pattern.compile("[\\p{Cntrl}\\u00a7]");
    private final Core plugin;
    private final WebsiteRepository website;
    private final Set<UUID> loading = new HashSet<>();
    private final Map<UUID, Draft> drafts = new HashMap<>();

    private WebsiteMenus(Core plugin) {
        this.plugin = plugin;
        this.website = new WebsiteRepository(() -> {
            Connection connection = Database.getInstance().getConnection();
            if (connection == null) throw new SQLException("Website SQL connection unavailable");
            return connection;
        });
    }

    public static void register(Core plugin) {
        WebsiteMenus menus = new WebsiteMenus(plugin);
        plugin.getCommand("announcements").setExecutor(menus);
        plugin.getCommand("appeals").setExecutor(menus);
        Bukkit.getPluginManager().registerEvents(menus, plugin);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player)) return false;
        Player player = (Player) sender;
        if (command.getName().equals("announcements")) {
            if (args.length != 0) return false;
            if (allowed(player, Mode.ANNOUNCEMENTS)) announcements(player, 0);
        } else if (args.length == 0) {
            if (allowed(player, Mode.MINE)) applications(player, Mode.MINE, 0);
        } else if (args.length == 1 && args[0].equalsIgnoreCase("review")) {
            if (allowed(player, Mode.REVIEW)) applications(player, Mode.REVIEW, 0);
        } else if (args.length > 1 && args[0].equalsIgnoreCase("reply")) {
            if (allowed(player, Mode.REVIEW)) reply(player, String.join(" ", Arrays.copyOfRange(args, 1, args.length)));
        } else {
            return false;
        }
        return true;
    }

    private boolean allowed(Player player, Mode mode) {
        if (!plugin.getConfig().getBoolean("modules.website-content", true)
                || !(Database.getInstance() instanceof HikariDatabase)) {
            player.sendMessage(text(player, "unavailable", "&cWebsite content is unavailable.", "&cSite içeriğine ulaşılamıyor."));
            return false;
        }
        if (mode != Mode.ANNOUNCEMENTS &&
                (plugin.getAuthManager() != null ? !plugin.getAuthManager().isAuthenticated(player) : !Bukkit.getOnlineMode())) {
            player.sendMessage(text(player, "login", "&cSign in to view applications.", "&cBaşvuruları görmek için giriş yapın."));
            return false;
        }
        if (mode == Mode.REVIEW && !player.hasPermission(REVIEW_PERMISSION)) {
            player.sendMessage(text(player, "permission", "&cYou cannot review applications.", "&cBaşvuruları değerlendirme yetkiniz yok."));
            return false;
        }
        return true;
    }

    private void announcements(Player player, int page) {
        Holder holder = pending(player, Mode.ANNOUNCEMENTS);
        query(player, holder, Mode.ANNOUNCEMENTS, () -> website.announcements(page * PAGE_SIZE, PAGE_SIZE + 1), rows -> {
            Consumer<Player> back = p -> announcements(p, page);
            for (int slot = 0; slot < Math.min(rows.size(), PAGE_SIZE); slot++) {
                WebsiteRepository.Announcement row = rows.get(slot);
                holder.put(slot, "PAPER", heading(row.title), metadata(row), p -> announcement(p, row, back));
            }
            pager(player, holder, page, rows.size(), p -> announcements(p, page - 1), p -> announcements(p, page + 1));
        });
    }

    private void announcement(Player player, WebsiteRepository.Announcement row, Consumer<Player> back) {
        Holder holder = pending(player, Mode.ANNOUNCEMENTS);
        query(player, holder, Mode.ANNOUNCEMENTS, () -> {
            String body = website.announcementBody(row.id);
            return body == null ? Collections.<String>emptyList() : lines(body);
        }, body -> content(player, Mode.ANNOUNCEMENTS, row, body, 0, back, null));
    }

    private void applications(Player player, Mode mode, int page) {
        Holder holder = pending(player, mode);
        String username = mode == Mode.MINE ? player.getName() : null;
        query(player, holder, mode, () -> website.applications(username, page * PAGE_SIZE, PAGE_SIZE + 1), rows -> {
            Consumer<Player> back = p -> applications(p, mode, page);
            for (int slot = 0; slot < Math.min(rows.size(), PAGE_SIZE); slot++) {
                WebsiteRepository.Application row = rows.get(slot);
                List<String> lore = metadata(row);
                if (mode == Mode.REVIEW) lore.add(ChatColor.AQUA + visible(row.applicant));
                lore.add(status(player, row.status));
                holder.put(slot, "BOOK", heading(row.title), lore, p -> application(p, mode, row, back));
            }
            pager(player, holder, page, rows.size(), p -> applications(p, mode, page - 1), p -> applications(p, mode, page + 1));
        });
    }

    private void application(Player player, Mode mode, WebsiteRepository.Application row, Consumer<Player> back) {
        if (mode == Mode.MINE) {
            List<String> reason = new ArrayList<>();
            reason.add(status(player, row.status));
            reason.addAll(lines(row.reason));
            content(player, mode, row, reason, 0, back, null);
            return;
        }
        Holder holder = pending(player, mode);
        query(player, holder, mode, () -> {
            List<WebsiteRepository.Answer> answers = website.answers(row.id);
            List<String> body = new ArrayList<>();
            for (WebsiteRepository.Answer answer : answers) {
                for (String line : StoreText.lore(answer.question, "", 44)) {
                    body.add(ChatColor.YELLOW + clean(line));
                }
                body.addAll(lines(answer.text));
                body.add("");
            }
            return body;
        }, body -> content(player, mode, row, body, 0, back, body.isEmpty() ? null : row));
    }

    private void content(Player player, Mode mode, WebsiteRepository.Announcement row, List<String> body,
                         int page, Consumer<Player> back, WebsiteRepository.Application review) {
        Holder holder = menu(player, mode);
        List<String> lore = metadata(row);
        if (review != null) lore.add(ChatColor.AQUA + visible(review.applicant));
        int start = page * LINES_PER_PAGE;
        if (body.isEmpty()) lore.add(text(player, "empty", "&7Nothing to show.", "&7Gösterilecek kayıt yok."));
        else lore.addAll(body.subList(start, Math.min(start + LINES_PER_PAGE, body.size())));
        holder.put(22, "BOOK", heading(row.title), lore, null);
        navigation(player, holder, 49, "back", "&eBack", "&eGeri", back);
        if (page > 0) navigation(player, holder, 45, "previous", "&ePrevious page", "&eÖnceki sayfa",
                p -> content(p, mode, row, body, page - 1, back, review));
        if (start + LINES_PER_PAGE < body.size()) navigation(player, holder, 53, "next", "&eNext page", "&eSonraki sayfa",
                p -> content(p, mode, row, body, page + 1, back, review));
        if (review != null) {
            holder.put(47, "EMERALD", text(player, "approve", "&aApprove", "&aOnayla"), Collections.emptyList(),
                    p -> confirm(p, review, true, viewer -> content(viewer, mode, row, body, page, back, review)));
            holder.put(51, "REDSTONE", text(player, "reject", "&cReject", "&cReddet"), Collections.emptyList(),
                    p -> confirm(p, review, false, viewer -> content(viewer, mode, row, body, page, back, review)));
        }
        player.openInventory(holder.inventory);
    }

    private void confirm(Player player, WebsiteRepository.Application row, boolean approve, Consumer<Player> back) {
        Holder holder = menu(player, Mode.REVIEW);
        String action = approve ? text(player, "approve", "&aApprove", "&aOnayla") : text(player, "reject", "&cReject", "&cReddet");
        holder.put(13, "BOOK", action + " " + heading(row.title),
                Collections.singletonList(ChatColor.AQUA + visible(row.applicant)), null);
        holder.put(29, "WRITABLE_BOOK", text(player, "write-reply", "&eWrite a reply", "&eYanıt yaz"),
                Collections.emptyList(), p -> {
                    drafts.put(p.getUniqueId(), new Draft(row.id, approve));
                    p.closeInventory();
                    p.sendMessage(text(p, "reply-instructions",
                            "&eUse /appeals reply <message> within two minutes to confirm and send your reply.",
                            "&eİki dakika içinde /appeals reply <mesaj> yazarak kararı ve yanıtı gönderin."));
                });
        holder.put(33, "PAPER", text(player, "without-reply", "&eConfirm without a message", "&eMesajsız onayla"),
                Collections.emptyList(), p -> save(p, new Draft(row.id, approve), null));
        navigation(player, holder, 49, "back", "&eBack", "&eGeri", back);
        player.openInventory(holder.inventory);
    }

    private void reply(Player player, String message) {
        Draft draft = drafts.get(player.getUniqueId());
        if (draft == null || System.nanoTime() >= draft.expires) {
            drafts.remove(player.getUniqueId());
            player.sendMessage(text(player, "no-draft", "&cChoose an application and a decision first.",
                    "&cÖnce başvuruyu ve vereceğiniz kararı seçin."));
        } else if (message.trim().isEmpty() || message.codePointCount(0, message.length()) > MAX_REASON_LENGTH) {
            player.sendMessage(text(player, "reply-length", "&cThe reply must be between 1 and 240 characters.",
                    "&cYanıt 1 ile 240 karakter arasında olmalı."));
        } else {
            save(player, draft, message.trim());
        }
    }

    private void save(Player player, Draft draft, String reason) {
        if (!allowed(player, Mode.REVIEW)) return;
        Holder holder = pending(player, Mode.REVIEW);
        query(player, holder, Mode.REVIEW, () -> website.reply(draft.id, draft.approve, reason), saved -> {
            drafts.remove(player.getUniqueId());
            String result = saved ? text(player, "saved", "&aThe application was answered.", "&aBaşvuru yanıtlandı.")
                    : text(player, "stale", "&eThe application changed. Open the latest entry.", "&eBaşvuru değişti. Güncel kaydı açın.");
            player.sendMessage(result);
            if (player.getOpenInventory().getTopInventory() == holder.inventory) {
                holder.put(22, saved ? "EMERALD" : "PAPER", result, Collections.emptyList(), null);
                navigation(player, holder, 49, "back", "&eBack", "&eGeri", viewer -> applications(viewer, Mode.REVIEW, 0));
            }
        }, true);
    }

    private Holder pending(Player player, Mode mode) {
        Holder holder = menu(player, mode);
        holder.put(22, "PAPER", text(player, "loading", "&7Loading…", "&7Yükleniyor…"), Collections.emptyList(), null);
        player.openInventory(holder.inventory);
        return holder;
    }

    private Holder menu(Player player, Mode mode) {
        String title;
        switch (mode) {
            case ANNOUNCEMENTS: title = text(player, "announcements", "&eAnnouncements", "&eDuyurular"); break;
            case REVIEW: title = text(player, "review", "&eApplication Review", "&eBaşvuru İnceleme"); break;
            default: title = text(player, "applications", "&eMy Applications", "&eBaşvurularım"); break;
        }
        Holder holder = new Holder(mode);
        holder.inventory = MenuInventoryFactory.create(holder, 54, title);
        return holder;
    }

    private void pager(Player player, Holder holder, int page, int size, Consumer<Player> previous, Consumer<Player> next) {
        if (size == 0) holder.put(22, "PAPER", text(player, "empty", "&7Nothing to show.", "&7Gösterilecek kayıt yok."),
                Collections.emptyList(), null);
        if (page > 0) navigation(player, holder, 45, "previous", "&ePrevious page", "&eÖnceki sayfa", previous);
        navigation(player, holder, 49, "close", "&eClose", "&eKapat", Player::closeInventory);
        if (size > PAGE_SIZE) navigation(player, holder, 53, "next", "&eNext page", "&eSonraki sayfa", next);
    }

    private void navigation(Player player, Holder holder, int slot, String key, String english, String turkish, Consumer<Player> action) {
        holder.put(slot, "ARROW", text(player, key, english, turkish), Collections.emptyList(), action);
    }

    private <T> void query(Player player, Holder holder, Mode mode, Work<T> work, Consumer<T> success) {
        query(player, holder, mode, work, success, false);
    }

    private <T> void query(Player player, Holder holder, Mode mode, Work<T> work, Consumer<T> success, boolean write) {
        UUID uuid = player.getUniqueId();
        if (!loading.add(uuid)) {
            fail(player, holder, "busy", "&ePlease wait for the current request.", "&eDevam eden isteğin bitmesini bekleyin.");
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            T result = null;
            boolean completed = false;
            try {
                result = work.run();
                completed = true;
            } catch (Exception failure) {
                plugin.getLogger().warning("[Website menus] " + mode + " failed (" + failure.getClass().getSimpleName() + ").");
            }
            T value = result;
            boolean ok = completed;
            if (!plugin.isEnabled()) return;
            Bukkit.getScheduler().runTask(plugin, () -> {
                loading.remove(uuid);
                if (!player.isOnline() || (!write && player.getOpenInventory().getTopInventory() != holder.inventory)) return;
                if (!allowed(player, mode)) return;
                if (ok) {
                    holder.inventory.clear(22);
                    success.accept(value);
                } else {
                    fail(player, holder, "error", "&cThe request failed. Reopen the menu to retry.",
                            "&cİstek tamamlanamadı. Yeniden denemek için menüyü açın.");
                }
            });
        });
    }

    private void fail(Player player, Holder holder, String key, String english, String turkish) {
        String message = text(player, key, english, turkish);
        if (player.getOpenInventory().getTopInventory() == holder.inventory) {
            holder.put(22, "BARRIER", message, Collections.emptyList(), null);
        } else {
            player.sendMessage(message);
        }
    }

    @EventHandler
    public void click(InventoryClickEvent event) {
        Inventory inventory = event.getView().getTopInventory();
        if (!(inventory.getHolder() instanceof Holder)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player) || !event.isLeftClick() || event.isShiftClick()) return;
        Holder holder = (Holder) inventory.getHolder();
        Consumer<Player> action = holder.actions.get(event.getRawSlot());
        if (action == null) return;
        Player player = (Player) event.getWhoClicked();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && player.getOpenInventory().getTopInventory() == inventory && allowed(player, holder.mode)) {
                action.accept(player);
            }
        });
    }

    @EventHandler
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) event.setCancelled(true);
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        drafts.remove(event.getPlayer().getUniqueId());
    }

    private static List<String> metadata(WebsiteRepository.Announcement row) {
        List<String> lore = new ArrayList<>();
        if (row.created != null) lore.add(ChatColor.GRAY + row.created);
        return lore;
    }

    private static String status(Player player, String status) {
        if ("approved".equals(status)) return text(player, "approved", "&aApproved", "&aOnaylandı");
        if ("rejected".equals(status)) return text(player, "rejected", "&cRejected", "&cReddedildi");
        return text(player, "pending", "&ePending", "&eOnay bekliyor");
    }

    private static String heading(String title) {
        return ChatColor.GOLD + clean(StoreText.title(title));
    }

    private static String visible(String value) {
        return clean(StoreText.plain(value));
    }

    private static List<String> lines(String value) {
        if (value == null || value.isEmpty()) return Collections.emptyList();
        List<String> result = new ArrayList<>();
        for (String line : StoreText.lore(value, "", 44)) result.add(ChatColor.WHITE + clean(line));
        return result;
    }

    private static String clean(String value) {
        return CONTROL_CODES.matcher(ChatColor.stripColor(value)).replaceAll("");
    }

    private static String text(Player player, String key, String english, String turkish) {
        String locale = LanguageManager.resolveProfileLocale(Profile.getProfile(player.getName()));
        String fallback = locale.startsWith("tr") ? turkish : english;
        return ChatColor.translateAlternateColorCodes('&', LanguageManager.get(locale, "website-menus." + key, fallback));
    }

    private enum Mode { ANNOUNCEMENTS, MINE, REVIEW }

    private interface Work<T> {
        T run() throws SQLException;
    }

    private static final class Draft {
        final int id;
        final boolean approve;
        final long expires = System.nanoTime() + TimeUnit.MINUTES.toNanos(2);

        Draft(int id, boolean approve) {
            this.id = id;
            this.approve = approve;
        }
    }

    private static final class Holder implements InventoryHolder {
        final Mode mode;
        final Map<Integer, Consumer<Player>> actions = new HashMap<>();
        Inventory inventory;

        Holder(Mode mode) {
            this.mode = mode;
        }

        void put(int slot, String material, String title, List<String> lore, Consumer<Player> action) {
            ItemStack item = MaterialResolver.createItemStack(material);
            ItemMeta meta = item.getItemMeta();
            meta.setDisplayName(title);
            meta.setLore(lore);
            item.setItemMeta(meta);
            inventory.setItem(slot, item);
            if (action != null) actions.put(slot, action);
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
