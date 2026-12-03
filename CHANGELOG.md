# Değişiklik geçmişi

## 5.2.0 — 3 December 2026

- Read recent website announcements and application replies in-game.
- Review pending website applications in-game and save decisions and replies to the site.
- Batch store catalog name lookups and load purchase history only when the player opens the store.
- Handle store inventory transfers and menu transitions safely.

## 5.1.0 — 3 December 2026

- Added the opt-in `/lottery` menu with server selection, live countdowns, ticket confirmation, credits and personal results.
- Added shared MySQL/MariaDB support for free and paid tickets, draw results and separate Discord event queues.
- Added lottery strings for all 19 supported languages.
- Updated the project homepage and feature graphics in English.

## 5.0.1 — 11 Ekim 2026

- `/zc` ve bazı menülerin ilk açılışındaki gecikme giderildi.
- Mağazadaki uzun açıklamalar lore satırlarına bölündü. Türkçe karakter ve bozuk metin gösterimleri düzeltildi.
- `/store` komutunun katalog yüklenirken veya boşken yanıtsız kalması düzeltildi. Boş mağaza menüsüne yenileme seçeneği eklendi.
- Kategori ve ürün seçeneklerinin paneldeki **Oyunda Göster** ayarına göre listelenmesi düzeltildi.
- Satın alma sırasında bakiye, stok ve fiyat kontrolleri düzenlendi. Aynı işlemin tekrarında ikinci kez kredi düşülmesi engellendi.
- Satın alınan ürünlerin panelde tanımlanan komutlarla teslim edilmesi düzeltildi. Paket ürünlerin seçenek ve teslimat kontrolleri düzenlendi.
- `store.send-to-other-servers` ayarı eklendi. `false` yalnızca bu sunucuya, `true` panelde seçilen diğer sunuculara da teslimat gönderir.
- Mağaza sunucusu `web-token` üzerinden eşleştirilir; ayrıca `store.server-id` girilmez.
- NPC ve hologramların modern sunucu sürümlerindeki metadata uyumluluğu düzeltildi.
- Son kredi hologramlarının ve PlaceholderAPI verilerinin yenilenmesi düzeltildi. Veritabanına erişilemediğinde mevcut veriler korunur.
- Özel oyuncu kafalarında texture ve SLIM modelinin korunması düzeltildi.
- Replay modülü kapalıyken oluşabilen dinleyici hatası giderildi.
- Güncelleme sistemi GitHub Releases'e taşındı. `/zc update`, yeni sürümü arka planda indirir ve yeniden başlatmada uygular.
- İndirilen JAR için boyut, eklenti sürümü ve varsa SHA-256 kontrolü eklendi. Başarısız indirmeler tekrar denenebilir.
