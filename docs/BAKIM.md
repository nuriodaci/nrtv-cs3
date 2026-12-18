# Bakım ve sorun giderme

## Selçuk güncellendiğinde

Önce sorunun nerede başladığını belirle. **Sadece alan adı değiştiyse kod değiştirme.** Eklenti kaynak sayfasından yeni hedefi bulur. Katalog istek üzerine yenilenir; 10 dakika geçince bir sonraki istekte alınır. Normal yenilemede ağ hatası olursa eldeki liste korunur ve 30 saniye sonra yeniden denenebilir. Oynatma adresi çözülemezse katalog bir kez zorla yenilenir.

1. `python build.py --test` çalıştır. Hata varsa önce yerel derleme veya kod sorununu gider.
2. `python build.py --test --live` çalıştır. Hangi aşamanın çalıştığını not et: giriş sayfası, kanal listesi, HLS, video parçası. Sadece bir kanal bozuksa aynı kategoride ikinci bir kanalı dene.
3. Aşağıdaki tablodan başlayarak yalnızca bozulan katmana müdahale et. Aynı hatayı temsil eden küçük, yapay bir test ekle.
4. Düzeltmeden sonra en az bir doğrudan TS ve bir WPNG kanalında birkaç parça boyunca gerçek oynatma dene. JVM testi, Android oynatıcı testi değildir.

| Belirti | İlk kontrol | İlgili kod |
|---|---|---|
| Giriş sayfası açılamıyor | DNS, bağlantı, HTTP durumu ve sertifika. 403 veya zaman aşımı, tek başına video formatının değiştiğini göstermez. | `Catalog.kt → Web`, `SplitTls.kt` |
| Wi-Fi'da çalışıyor, mobil veride "Trust anchor ... not found" veya sertifika hatası | Operatör DNS'te engel sunucusunun IP'sini veriyor. Bağlantı hatasında adres DNS-over-HTTPS (1.1.1.1, 8.8.8.8) ile çözülür. Hata sürüyorsa mesajdaki `sertifika: ..., veren: ...` ve IP bilgisine bak: veren gerçek bir sertifika kuruluşu değilse araya giren bir sunucu var. | `SplitTls.resolve()`, `SplitTls.get()` |
| Giriş bağlantısı bulunamadı | Sabit giriş adresi, bağlantının metni veya içindeki resmin alt metni değişti mi? Geçici alan adını kalıcı adres olarak yazma. | `Site.SELCUKSPORT`, `discover()` |
| 7/24 TV bulunamadı veya boş | Sekmenin metni, hedef ID, kanal adı, kimlik ve geçerli bağlantı sayısı. Sabit sekme numarası kullanma. | `Catalog.discover()` |
| Kanal görünüyor ama HLS bulunamıyor | Oynatıcı yapılandırması mı okunamıyor, yoksa bulunan yayın adresi HTML mi dönüyor? | `SelcukConfig.bases()`, `Catalog.resolveOnce()` |
| HLS var, sadece bazı kanallar oynamıyor | Parçanın içerik türünü ve imzasını karşılaştır. Dosya uzantısına güvenme. | `SelcukInterceptor.kt` |
| WPNG sürüm, boyut veya doğrulama hatası | Önce eski referansı çalıştır. Ardından yeni, izinli bir örneği ayrı tutarak [WPNG kontrolünü](WPNG.md) yap. | `Wpng.kt` ve `reference/wpng.mjs` |
| JVM geçiyor, uygulama açmıyor | Eski eklenti kopyası, CloudStream sürümü, dahili oynatıcı ve bağlantının kaynak bilgisi. | `NrtvPlugin.kt → Nrtv.getVideoInterceptor()` |

### Selçuk sabitleri nerede?

| Ne | Dosya | Ne zaman değişir |
|---|---|---|
| Oynatıcı yapılandırma anahtarı ve katsayıları (`31`, `7`) | `src/SelcukConfig.kt → CONFIG` | "Selçuk oynatıcı yapılandırması tanınmadı" hatası |
| WPNG sabit anahtarı (K1, sekiz 64 bit sabit) | `src/Wpng.kt → K1` | Tüm WPNG parçalarında "doğrulama etiketi tutmadı" |
| WPNG sürüm kontrolü (`5`) ve başlık düzeni | `src/Wpng.kt → decode()` | "desteklenmeyen sürüm" veya "başlık geçersiz" |
| Yayın adresi kalıbı (`{base}{id}/playlist.m3u8`) | `src/Catalog.kt → resolveOnce()` | Kanal var, HLS bulunamıyor |

Anahtar değiştiğinde aynı değeri `reference/wpng.mjs → deriveK1()` içinde de güncelle ve iki uygulamayı aynı örnekle karşılaştır. Biçim ayrıntıları için [WPNG.md](WPNG.md).

## Diğer kategoriler

- **KOOL:** `kool.ws/#/channels` sayfasındaki **Live TV → Turkey → A-Z** seçiminin JSON istekleri kullanılır. `Kool.stations()` her sayfada `filter[group]=Turkey` ve `sort=name` gönderir, `nextCursor` bitene kadar devam eder. Yalnızca Türkiye etiketli `live` kayıtları alınır; film ve dizi kataloğu okunmaz. `Kool.resolve()` her oynatmada yeni bir canlı HLS adresi ister. Bazı yayın listeleri HTTP kullanır; katalog ve çözümleme istekleri HTTPS kalır. Android ağ politikası HTTP'yi engellerse bu kanallar açılmayabilir.
- **ARDASPOR:** `ardaspor.live` girişinden TV kategorisi okunur. Liste boşsa `discover()`, liste dolu ama kanal açılmıyorsa `ardaSource()` içindeki oynatıcı sayfası ve iframe zincirini kontrol et.
- **MAHSUNSPORTS:** `mahsunsports.com` girişinden sonra kanal dizisi okunur. Veri betiğinin adı veya alanlar değiştiyse `mahsunList()`, sunucu listesi değiştiyse `resolveOnce()` ile başla.
- **SELCUKSPORT:** sabit giriş `www.selcuksportshd.is`. Yalnızca 7/24 TV sekmesi kullanılır.

Kayıtlı kanal anahtarı `https://nrtv.invalid/SITE/kimlik` biçimindedir. Bu gerçek bir ağ adresi değildir. Favorilerin bozulmaması için alan adı değişimini kanal kimliğine yansıtma.

## Bağımlılıklar ve hata bildirimi

- SHA-256 uyuşmazlığında önce ilgili önbellek dosyasını silip normal derlemeyi tekrarla. `--update-lock` bir hata giderme seçeneği değildir. Sürüm yükseltirken önce kaynağı doğrula, eski önbelleği temizle, sonra kilidi güncelle ve farkı incele.
- Hata kaydına eklenti ve CloudStream sürümünü, cihazı, kategoriyi, zamanı ve hata aşamasını yaz. Tam yayın URL’lerini, istek başlıklarını, anahtarları, ham parçaları ve kişisel dizinleri ekleme.
