package dev.zonely.whiteeffect.website;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class WebsiteRepositoryIntegrationTest {
    private static final String ROOT = "jdbc:mariadb://127.0.0.1:33307/";
    private static final String DATABASE = "zonely_website_test";
    private static final String USER = "root";
    private static final String PASSWORD = "zonely_local_test_only";
    private final WebsiteRepository repository = new WebsiteRepository(this::connect);

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(ROOT + DATABASE, USER, PASSWORD);
    }

    @Before
    public void createFixture() throws SQLException {
        String url = System.getenv("ZONELY_WEBSITE_TEST_URL");
        assumeTrue(url != null);
        assertEquals(ROOT + DATABASE, url);
        try (Connection connection = DriverManager.getConnection(ROOT, USER, PASSWORD);
             Statement sql = connection.createStatement()) {
            sql.execute("CREATE DATABASE IF NOT EXISTS " + DATABASE + " CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci");
        }
        try (Connection connection = connect(); Statement sql = connection.createStatement()) {
            sql.execute("DROP TABLE IF EXISTS broadcasts, appeal_answers, appeal_questions, appeals, userslist");
            sql.execute("CREATE TABLE userslist (id INT PRIMARY KEY, nick TEXT) ENGINE=InnoDB");
            sql.execute("CREATE TABLE broadcasts (id INT PRIMARY KEY, userid INT, title VARCHAR(255), content TEXT,"
                    + " created_at DATETIME) ENGINE=InnoDB");
            sql.execute("CREATE TABLE appeals (id INT PRIMARY KEY, title VARCHAR(255)) ENGINE=InnoDB");
            sql.execute("CREATE TABLE appeal_questions (id INT PRIMARY KEY, appeal_id INT, question TEXT, row_order INT) ENGINE=InnoDB");
            sql.execute("CREATE TABLE appeal_answers (id INT PRIMARY KEY, appeal_id INT, question_id INT, userid INT, "
                    + "status ENUM('pending','approved','rejected') DEFAULT 'pending', reason TEXT, answer TEXT, "
                    + "created_at DATETIME DEFAULT CURRENT_TIMESTAMP) ENGINE=InnoDB");
            sql.execute("INSERT INTO userslist VALUES (1,'Applicant'),(2,'Other'),(3,'José')");
            sql.execute("INSERT INTO appeals VALUES (1,'Team'),(2,'Builder')");
            sql.execute("INSERT INTO appeal_questions VALUES (1,1,'First question',0),(2,1,'Second question',1)");
        }
    }

    @Test
    public void pagesLatestAnnouncementsAndExcludesOrphanedPosts() throws Exception {
        try (Connection connection = connect(); Statement sql = connection.createStatement()) {
            for (int id = 1; id <= 64; id++) {
                sql.execute("INSERT INTO broadcasts VALUES (" + id + ",1,'Announcement','<p>Duyuru</p>','2026-12-03')");
            }
            sql.execute("INSERT INTO broadcasts VALUES (65,1,'Older','<p>Older</p>','2026-12-02'),"
                    + "(66,99,'Hidden','Orphaned','2026-12-04')");
        }
        List<WebsiteRepository.Announcement> first = repository.announcements(0, 46);
        List<WebsiteRepository.Announcement> second = repository.announcements(45, 46);
        assertEquals(46, first.size());
        assertEquals(64, first.get(0).id);
        assertEquals(20, second.size());
        assertEquals(first.get(45).id, second.get(0).id);
        assertEquals(65, second.get(19).id);
        assertEquals("<p>Duyuru</p>", repository.announcementBody(64));
        assertNull(repository.announcementBody(66));
    }

    @Test
    public void repliesOnceAndMakesDecisionVisibleToTheRightApplicant() throws Exception {
        try (Connection connection = connect(); Statement sql = connection.createStatement()) {
            sql.execute("INSERT INTO appeal_answers (id,appeal_id,question_id,userid,status,answer) VALUES "
                    + "(1,1,1,1,'rejected','Old answer'),(2,1,1,1,'pending','Updated answer'),"
                    + "(3,1,2,1,NULL,'Second answer'),(4,1,1,2,'pending','Private answer'),"
                    + "(5,1,1,3,'pending','Accented account')");
        }
        assertEquals(3, repository.applications(null, 0, 46).size());
        assertEquals(3, repository.applications("applicant", 0, 46).get(0).id);
        assertEquals(4, repository.applications("Other", 0, 46).get(0).id);
        assertTrue(repository.applications("Jose", 0, 46).isEmpty());
        assertTrue(repository.answers(2).isEmpty());
        assertEquals("Updated answer", repository.answers(3).get(0).text);
        assertEquals("Second answer", repository.answers(3).get(1).text);
        assertFalse(repository.reply(2, true, "stale"));

        ExecutorService threads = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Boolean> approve = threads.submit(() -> {
                start.await();
                return repository.reply(3, true, "Başvurunuz değerlendirildi.");
            });
            Future<Boolean> reject = threads.submit(() -> {
                start.await();
                return repository.reply(3, false, "Başvurunuz değerlendirildi.");
            });
            start.countDown();
            assertNotEquals(approve.get(10, TimeUnit.SECONDS), reject.get(10, TimeUnit.SECONDS));
        } finally {
            threads.shutdownNow();
        }

        assertFalse(repository.reply(3, true, "duplicate"));
        assertEquals(2, repository.applications(null, 0, 46).size());
        WebsiteRepository.Application result = repository.applications("Applicant", 0, 46).get(0);
        assertEquals("Başvurunuz değerlendirildi.", result.reason);
        assertNull(repository.applications("Other", 0, 46).get(0).reason);
        try (Connection connection = connect(); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT id, status, reason FROM appeal_answers WHERE userid=1 ORDER BY id")) {
            assertTrue(rows.next());
            assertEquals("rejected", rows.getString("status"));
            assertNull(rows.getString("reason"));
            for (int id = 2; id <= 3; id++) {
                assertTrue(rows.next());
                assertEquals(id, rows.getInt("id"));
                assertEquals(result.status, rows.getString("status"));
                assertEquals(result.reason, rows.getString("reason"));
            }
        }
    }
}
