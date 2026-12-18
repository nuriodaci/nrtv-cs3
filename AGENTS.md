# Proje kuralı: yayın kaynaklarının adları

- Hiçbir README dosyasında veya commit mesajında (başlık ve gövde dahil) yayın kaynağının adını, kısa adını ya da alan adını kullanma. Bu kural bağlantılar, dosya yolları, komut örnekleri ve otomatik oluşturulan mesajlar için de geçerlidir.
- Değişikliği kaynağın adıyla değil, işleviyle anlat. Örnek: “Canlı TV listesine ülke filtresi eklendi.”
- Yeni bir kaynak eklerken `.githooks/commit-msg` denetimini tam ve kısa adlarını kapsayacak şekilde güncelle. Denetimi atlama.
- Yeni klonlarda denetimi `git config --local core.hooksPath .githooks` ile etkinleştir.
