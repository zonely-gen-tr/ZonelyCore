CREATE TABLE IF NOT EXISTS zonely_lottery_rounds (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    title VARCHAR(90) NOT NULL,
    enabled TINYINT NOT NULL DEFAULT 0,
    ends_at BIGINT NOT NULL,
    winner_count SMALLINT NOT NULL,
    servers_json TEXT NOT NULL,
    prizes_json TEXT NOT NULL,
    discord_json TEXT NOT NULL,
    settings_json MEDIUMTEXT NOT NULL,
    settled_at BIGINT NULL,
    INDEX lottery_due (enabled, settled_at, ends_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS zonely_lottery_tickets (
    round_id BIGINT NOT NULL,
    number BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    player VARCHAR(32) NOT NULL,
    server_id INT NOT NULL,
    created_at BIGINT NOT NULL,
    paid TINYINT NOT NULL DEFAULT 0,
    PRIMARY KEY (round_id, number),
    FOREIGN KEY (round_id) REFERENCES zonely_lottery_rounds (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS zonely_lottery_round_servers (
    round_id BIGINT NOT NULL,
    server_id INT NOT NULL,
    PRIMARY KEY (round_id, server_id),
    FOREIGN KEY (round_id) REFERENCES zonely_lottery_rounds (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS zonely_lottery_purchase_requests (
    request_id CHAR(36) NOT NULL PRIMARY KEY,
    round_id BIGINT NOT NULL,
    ticket_number BIGINT NOT NULL,
    UNIQUE KEY lottery_purchase_ticket (round_id, ticket_number),
    FOREIGN KEY (round_id, ticket_number) REFERENCES zonely_lottery_tickets (round_id, number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS zonely_lottery_demo_wallets (
    account_id BIGINT NOT NULL PRIMARY KEY,
    balance BIGINT NOT NULL DEFAULT 50
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS zonely_lottery_winners (
    round_id BIGINT NOT NULL,
    position SMALLINT NOT NULL,
    ticket_number BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    player VARCHAR(32) NOT NULL,
    prize VARCHAR(255) NOT NULL,
    won_at BIGINT NOT NULL,
    PRIMARY KEY (round_id, position),
    UNIQUE KEY lottery_winner_account (round_id, account_id),
    FOREIGN KEY (round_id, ticket_number) REFERENCES zonely_lottery_tickets (round_id, number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS zonely_lottery_discord_queue (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    round_id BIGINT NOT NULL,
    kind VARCHAR(16) NOT NULL,
    event_key BIGINT NOT NULL,
    server_id INT NOT NULL DEFAULT 0,
    content TEXT NOT NULL,
    status VARCHAR(12) NOT NULL DEFAULT 'pending',
    due_at BIGINT NOT NULL,
    UNIQUE KEY lottery_discord_event (round_id, kind, event_key),
    INDEX lottery_discord_due (status, due_at),
    FOREIGN KEY (round_id) REFERENCES zonely_lottery_rounds (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
