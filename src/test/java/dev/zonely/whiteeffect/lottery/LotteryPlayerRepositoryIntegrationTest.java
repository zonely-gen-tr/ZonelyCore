package dev.zonely.whiteeffect.lottery;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public class LotteryPlayerRepositoryIntegrationTest {
    private static final String LOCAL_URL = "jdbc:mariadb://127.0.0.1:33337/zonely_lottery_test";
    private static final String WEBSITE = "https://example.test/lottery";

    @Test
    public void sharesRoundLimitsBalanceRequestsAndWinnings() throws Exception {
        String url = System.getenv("ZONELY_LOTTERY_TEST_URL");
        assumeTrue(url != null);
        assertEquals("Only the isolated local test database is supported", LOCAL_URL, url);
        Class.forName("org.mariadb.jdbc.Driver");

        LotteryPlayerRepository players = new LotteryPlayerRepository(this::connect);
        LotteryDrawRepository draw = new LotteryDrawRepository(this::connect);
        long future = Instant.now().getEpochSecond() + 300;
        try (Connection db = connect(); Statement sql = db.createStatement()) {
            String schema = new String(Files.readAllBytes(Paths.get("src/main/resources/lottery-schema.sql")), StandardCharsets.UTF_8);
            for (String ddl : schema.split(";")) if (!ddl.trim().isEmpty()) sql.execute(ddl);
            sql.execute("CREATE TABLE userslist (id INT PRIMARY KEY,nick VARCHAR(16) UNIQUE,credit DECIMAL(18,2)) ENGINE=InnoDB");
            sql.execute("CREATE TABLE plugin_servers (id INT PRIMARY KEY,name VARCHAR(40),row_order INT) ENGINE=InnoDB");
            sql.execute("INSERT INTO userslist VALUES (1,'LocalBuyer',50.50),(2,'OtherBuyer',0)");
            sql.execute("INSERT INTO plugin_servers VALUES (1,'Survival',1),(2,'Skyblock',2)");
            addRound(db, 1, future, "{\"free\":true,\"paid\":false,\"limit\":5,\"price\":0}");
            addRound(db, 2, future, "{\"free\":false,\"paid\":true,\"limit\":2,\"price\":20}");
            addRound(db, 3, future, "{\"free\":true,\"paid\":false,\"limit\":5,\"price\":0}");
            sql.execute("INSERT INTO zonely_lottery_round_servers VALUES (1,1),(2,2)");
        }

        assertEquals("Survival", players.servers().get(0).name);
        assertEquals(1, players.rounds(0, future - 10).size());
        assertEquals(2, players.rounds(1, future - 10).size());
        assertEquals(2, players.rounds(2, future - 10).size());
        reject("closed", () -> players.enter(UUID.randomUUID(), "LocalBuyer", 2, 1, true, 20, WEBSITE));
        reject("price-changed", () -> players.enter(UUID.randomUUID(), "LocalBuyer", 2, 2, true, 19, WEBSITE));
        reject("insufficient", () -> players.enter(UUID.randomUUID(), "OtherBuyer", 2, 2, true, 20, WEBSITE));

        LotteryPlayerRepository.Receipt first = players.enter(UUID.randomUUID(), "LocalBuyer", 1, 1, false, 0, WEBSITE);
        assertEquals(1, first.number);
        assertMoney("50.50", first.balance);
        reject("free-today", () -> players.enter(UUID.randomUUID(), "LocalBuyer", 1, 1, false, 0, WEBSITE));

        UUID request = UUID.randomUUID();
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<LotteryPlayerRepository.Receipt> one = workers.submit(() -> players.enter(request, "LocalBuyer", 2, 2, true, 20, WEBSITE));
            Future<LotteryPlayerRepository.Receipt> two = workers.submit(() -> players.enter(request, "LocalBuyer", 2, 2, true, 20, WEBSITE));
            assertEquals(1, one.get(8, TimeUnit.SECONDS).number);
            assertEquals(1, two.get(8, TimeUnit.SECONDS).number);
        } finally {
            workers.shutdownNow();
        }
        assertMoney("30.50", players.account("LocalBuyer").balance);
        assertEquals(2, players.enter(UUID.randomUUID(), "LocalBuyer", 2, 2, true, 20, WEBSITE).number);
        assertMoney("10.50", players.account("LocalBuyer").balance);
        reject("ticket-limit", () -> players.enter(UUID.randomUUID(), "LocalBuyer", 2, 2, true, 20, WEBSITE));
        assertEquals(3, players.records(1, false).size());
        assertTrue(players.records(2, false).isEmpty());

        try (Connection db = connect(); Statement sql = db.createStatement()) {
            try (ResultSet counts = sql.executeQuery("SELECT COUNT(*),COUNT(DISTINCT event_key) FROM zonely_lottery_discord_queue WHERE round_id=2 AND kind='participant'")) {
                assertTrue(counts.next());
                assertEquals(2, counts.getInt(1));
                assertEquals(2, counts.getInt(2));
            }
            sql.execute("UPDATE zonely_lottery_rounds SET ends_at=0 WHERE id=2");
        }
        assertTrue(draw.settle(2, 2, Instant.now().getEpochSecond(), WEBSITE));
        assertFalse(draw.settle(2, 2, Instant.now().getEpochSecond(), WEBSITE));
        assertEquals("VIP", players.records(1, true).get(0).prize);
        assertTrue(players.records(2, true).isEmpty());
        assertEquals(1, players.enter(request, "LocalBuyer", 2, 2, true, 20, WEBSITE).number);
        assertMoney("10.50", players.account("LocalBuyer").balance);
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(LOCAL_URL, "root", "zonely_lottery_local_only");
    }

    private static void addRound(Connection db, int id, long future, String settings) throws Exception {
        String sql = "INSERT INTO zonely_lottery_rounds (id,title,enabled,ends_at,winner_count,servers_json,prizes_json,discord_json,settings_json) "
                + "VALUES (?,?,1,?,1,'[]','[\"VIP\"]',?,?)";
        try (PreparedStatement row = db.prepareStatement(sql)) {
            row.setInt(1, id);
            row.setString(2, "Test round " + id);
            row.setLong(3, future);
            row.setString(4, "{\"participantUrl\":\"https://discord.com/api/webhooks/1/fixture\",\"templates\":{\"participant\":\"{lottery} {player} {ticket}\"}}");
            row.setString(5, settings);
            row.executeUpdate();
        }
    }

    private static void reject(String key, Work call) throws Exception {
        try {
            call.run();
            fail("Expected " + key);
        } catch (LotteryPlayerRepository.Rejected result) {
            assertEquals(key, result.key);
        }
    }

    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual));
    }

    @FunctionalInterface
    private interface Work { void run() throws Exception; }
}
