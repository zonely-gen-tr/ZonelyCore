package dev.zonely.whiteeffect.lottery;

import dev.zonely.whiteeffect.Core;
import dev.zonely.whiteeffect.database.Database;
import dev.zonely.whiteeffect.database.HikariDatabase;
import dev.zonely.whiteeffect.store.StoreDeliveryRepository;
import dev.zonely.whiteeffect.store.StorePurchaseService;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Bukkit;

final class LotteryWorker {
    private final Core plugin;
    private final StoreDeliveryRepository servers;
    private final LotteryDrawRepository lottery;
    private final AtomicBoolean busy = new AtomicBoolean();

    private LotteryWorker(Core plugin, StorePurchaseService.Connections connections) {
        this.plugin = plugin;
        servers = new StoreDeliveryRepository(connections);
        lottery = new LotteryDrawRepository(connections);
    }

    static void register(Core plugin) {
        if (!(Database.getInstance() instanceof HikariDatabase)) return;
        LotteryWorker worker = new LotteryWorker(plugin, () -> Database.getInstance().getConnection());
        Bukkit.getScheduler().runTaskTimer(plugin, worker::poll, 20L, 200L);
    }

    private void poll() {
        if (!plugin.getConfig().getBoolean("modules.lottery", false) ||
                !plugin.getConfig().getBoolean("lottery.shared-database", false) ||
                !busy.compareAndSet(false, true)) return;
        String token = plugin.getConfig().getString("web-token", "");
        String website = plugin.getConfig().getString("lottery.web-url", "");
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                int server = servers.resolveServer(token);
                if (server <= 0) return;
                long now = Instant.now().getEpochSecond();
                for (long id : lottery.dueRounds(server, now)) {
                    if (!plugin.isEnabled()) return;
                    lottery.settle(id, server, now, website);
                }
                for (int count = 0; count < 8 && plugin.isEnabled(); count++) {
                    LotteryDrawRepository.Job job = lottery.claim(server, Instant.now().getEpochSecond());
                    if (job == null) break;
                    send(job);
                }
            } catch (SQLException | RuntimeException failure) {
                plugin.getLogger().warning("[Lottery] Check the shared lottery schema and server token (" + failure.getClass().getSimpleName() + ").");
            } finally {
                busy.set(false);
            }
        });
    }

    private void send(LotteryDrawRepository.Job job) throws SQLException {
        long now = Instant.now().getEpochSecond();
        if (job.url.isEmpty()) {
            lottery.finish(job.id, "cancelled", now);
            return;
        }
        LotteryDiscordWebhook.Response response;
        try {
            response = new LotteryDiscordWebhook(job.url).publishContent(job.content);
        } catch (IllegalArgumentException failure) {
            lottery.finish(job.id, "failed", now);
            return;
        } catch (IOException failure) {
            // Discord might have accepted a timed-out request. Preserve it for inspection.
            lottery.finish(job.id, "uncertain", now);
            return;
        }
        if (response.status == 429) lottery.finish(job.id, "pending", now + response.retryAfter);
        else if (response.status >= 200 && response.status < 300) lottery.finish(job.id, "sent", now);
        else lottery.finish(job.id, response.status >= 500 ? "uncertain" : "failed", now);
    }
}
