# Lotteries

## Enter a draw in Minecraft

1. Use `/lottery` and select a server. **All Servers** shows draws with no server restriction.
2. Open a draw to see its closing date, live countdown, number of winners, ticket limit and prizes. Entry closes when the countdown reaches zero, including on a confirmation screen that is already open.
3. Choose an available ticket type and confirm. The receipt shows your ticket number on your player head.

The center of the bottom row shows your credit balance. **My Tickets** and **My Winnings** show your own records with the draw, ticket number and date. Use **Back** to return to the list.

## Connect the server

Use a compatible Zonely website module and the same MySQL or MariaDB database as the website. Install the [lottery schema](../src/main/resources/lottery-schema.sql) before enabling the module. Use this server's `web-token` from the site panel.

```yaml
modules:
  lottery: true
lottery:
  shared-database: true
  web-url: "https://example.com/lottery"
```

Players need a verified game session and a Zonely website account matching their in-game name. Paid tickets debit the site's credits. Free tickets can be claimed once per day per draw, using the Europe/Istanbul date boundary. Ticket price and limit are checked at confirmation.

## Manage a draw

Create and edit draws under **Miscellaneous → Lottery** in the compatible website module. Choose servers, a draw date, the number of winners, ticket limits and prizes. When the draw closes, an eligible running ZonelyCore server records the result. Use separate Discord channels for announcements and participation. The optional `lottery.web-url` setting fills the `{url}` field in Discord messages.
