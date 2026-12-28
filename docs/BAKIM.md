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

## İnat TV (INAT)

Eklenti iki kanal listesini de cihazdan alır. PHP, ayrı bir sunucu veya kayıtlı M3U dosyası gerekmez. **Bir kanalın yayın adresi değiştiğinde koda yeni adres yazma.** Önce hangi adımın bozulduğunu bul.

### Normal çalışma

1. [Inat.kt](../src/Inat.kt) içindeki `channels()` spor ve TV listelerini ayrı ayrı ister. Bir istek başarısız olursa diğeriyle devam eder. `parse()` web sayfası, tanıtım bağlantısı ve DRM kayıtlarını eler. [Catalog.kt](../src/Catalog.kt) aynı kimliğe sahip kayıtları tekilleştirir. `A`, `B` gibi farklı seçenekler ayrı kalır.
2. Favorilere yayın adresi değil, kanal adından türetilen `INAT/kimlik` kaydedilir. Liste 10 dakika bellekte kalır. Süre bitince ilk istekte yenilenir. İki liste de alınamazsa normal yenilemede son başarılı liste korunur ve 30 saniye sonra yeniden denenebilir.
3. Kanal açılınca `resolve()` doğrudan adresi listeden alır (`live_url_mode`), kanalın çözümleme isteğini yeniden yapar (`tekli_regex_lb…`) veya sayfadan HLS adresini okur (diğer `tekli_regex…` türleri). Çözümleme sonucu diske yazılmaz. Oynatma öncesi çözümleme veya HLS kontrolü başarısız olursa katalog bir kez yenilenip aynı kimlik tekrar denenir.
4. `Catalog.validate()` canlı HLS listesini kontrol eder. `Web.playlist()` ve [NrtvPlugin.kt](../src/NrtvPlugin.kt) içindeki `loadLinks()` aynı kanala ait başlıkları kullanır. Yayın başladıktan sonra adresin süresi dolarsa kanalı tekrar aç.

### Soruna göre güncelleme

| Belirti | Kontrol ve müdahale |
|---|---|
| Kategori boş veya yalnızca bir grup var | `channels()` içinde iki isteğin HTTP durumunu ve ayrı ayrı dönen satır sayısını kontrol et. Adres değiştiyse yalnızca doğruladığın `SPORTS` veya `TV` sabitini güncelle. İkisi de reddediliyorsa önce cihaz saatini ve `signed()` içindeki istek biçimini kontrol et. |
| HTTP 200 geliyor ama liste çözülemiyor | Yanıtın HTML hata sayfası olmadığını kontrol et. `decode()` sonrasında JSON dizisi beklenir. Alanlar değiştiyse `parse()` ve `fields()` için küçük, yapay bir örnek ekle. Kimlik üretimini gereksiz yere değiştirme; favoriler etkilenir. |
| Yalnızca belli türde kanallar açılmıyor | Önce `chType` değerini belirle. Doğrudan kanallarda `chUrl`, katmanlı yanıtlarda `resolveData()`, sayfa tabanlı kanallarda `resolve()` içindeki ayraçları kontrol et. Sunucudan gelen deseni doğrudan regex olarak çalıştırma. |
| Liste var, oynatıcı 403 veriyor | `readHeaders()` → `media()` → `Web.playlist()` → `loadLinks()` sırasıyla `User-Agent`, `Referer`, `Origin` ve `X-Requested-With` aktarımını karşılaştır. Başlıkları tüm kaynaklara sabitleme. Liste ve çözümleme HTTPS kullanır; bazı medya adresleri HTTP olduğu için Android ağ politikası bunları engelleyebilir. |
| HLS açılıyor ama görüntü yok | Ana listeyi, varsa alt listeyi ve son video parçasını ayrı dene. Bir kanaldaki CDN hatası için tüm kaynağın kodunu değiştirme. |

### Değişikliği doğrulama

Depo kökünden çalıştır:

```sh
python build.py --test
python build.py --test --live-inat
python tools/check_package.py
```

- İlk komut çevrimdışı testleri çalıştırır. Yeni davranış için [InatTest.kt](../test/InatTest.kt) içindeki `InatFixture` örneklerini güncelle. Gerçek yanıtları, anahtarları veya süreli URL’leri test verisine koyma.
- İkinci komut güncel kanal sayısını ve tür dağılımını yazdırır. `liveInat()` beş örnekte HLS ve gerçek video parçasının başlangıcını denetler. Bir örnek başarısız olursa komut hata verir. Kanal adı değişmişse önce yeni kimliği doğrula, sonra yalnızca test örneğini güncelle. Kanal sayısı sabit değildir; listelenmek oynatma garantisi değildir.
- Son komut paketi denetler. Ayrıca Android’de aramayı, favoriden açmayı, kanal geçişini ve 10 dakika sonra yeniden açmayı dene. Dağıtım için [sürüm hazırlama adımlarını](README.md#sürüm-hazırlama) izle.

## Diğer kategoriler

- **KOOL:** `kool.ws/#/channels` sayfasındaki **Live TV → Turkey → A-Z** seçiminin JSON istekleri kullanılır. `Kool.stations()` her sayfada `filter[group]=Turkey` ve `sort=name` gönderir, `nextCursor` bitene kadar devam eder. Yalnızca Türkiye etiketli `live` kayıtları alınır; film ve dizi kataloğu okunmaz. `Kool.resolve()` her oynatmada yeni bir canlı HLS adresi ister. Bazı yayın listeleri HTTP kullanır; katalog ve çözümleme istekleri HTTPS kalır. Android ağ politikası HTTP'yi engellerse bu kanallar açılmayabilir.
- **ARDASPOR:** `ardaspor.live` girişinden TV kategorisi okunur. Liste boşsa `discover()`, liste dolu ama kanal açılmıyorsa `ardaSource()` içindeki oynatıcı sayfası ve iframe zincirini kontrol et.
- **MAHSUNSPORTS:** `mahsunsports.com` girişinden bulunan güncel sitede `/api/program?lang=en` yanıtının `__channels` dizisi okunur. Maç kayıtları ve `available: false` olan kanallar alınmaz. Liste yapısı değiştiyse `mahsunList()`, oynatıcıdaki sunucu listesi değiştiyse `resolveOnce()` ile başla.
- **SELCUKSPORT:** sabit giriş `www.selcuksportshd.is`. Yalnızca 7/24 TV sekmesi kullanılır.
- **PATRONSPOR:** kodda yalnızca sabit giriş `patronspor.ch/canli/` bulunur. Sonraki bütün adresler her yenilemede sayfadan okunur:
  1. **Canlı Maç İzle** bağlantısı güncel maç sayfasını verir (`landingPage()`).
  2. Metni `7/24` olan sekmenin `data-tab` değeri, sayfa betiğindeki aynı anahtarlı liste adresini gösterir (`endpoints = { channels: 'https://…' }`). Liste, `Mac` ve `URL` alanlarını içeren bir JSON dizisidir (`patronList()`).
  3. Oynatıcı sayfası (`ch.html?id=…`) içindeki `domainUrl` güncel `baseurl` değerini verir. Yayın adresi `{baseurl}{id}` ve betikteki `+ '/mono.m3u8'` ekinden oluşur (`patronStream()`).
  4. CDN önündeki Cloudflare güvenlik duvarı `Referer`, `Sec-Fetch-Mode`, `Accept-Language` ve `User-Agent` başlıkları eksikse 403 döndürür. Bu başlıklar listeye ve video parçalarına `Stream.headers` ile aktarılır.
  5. Video parçaları `.jpg` uzantılıdır: küçük bir JPEG başlığından sonra düz MPEG-TS gelir. `PatronInterceptor` ilk TS eşzamanlama baytını arayıp başlığı kırpar.

  Liste boşsa sırayla buton metnini, sekme metnini ve betikteki adres anahtarını kontrol et. HLS 403 dönüyorsa yanıtın Cloudflare "blocked" sayfası olup olmadığına bak ve Chrome ağ kaydındaki başlıklarla karşılaştır. Liste geliyor ama görüntü yoksa parçanın ilk baytlarına bak. Doğrulama: `python build.py --test --live-patron`. Kanalların bir kısmı zaman zaman yayın dışı olabilir (HTTP 520); komut ancak hiçbir örnek oynamazsa hata verir.

Kayıtlı kanal anahtarı `https://nrtv.invalid/SITE/kimlik` biçimindedir. Bu gerçek bir ağ adresi değildir. Favorilerin bozulmaması için alan adı değişimini kanal kimliğine yansıtma.

## Bağımlılıklar ve hata bildirimi

- SHA-256 uyuşmazlığında önce ilgili önbellek dosyasını silip normal derlemeyi tekrarla. `--update-lock` bir hata giderme seçeneği değildir. Sürüm yükseltirken önce kaynağı doğrula, eski önbelleği temizle, sonra kilidi güncelle ve farkı incele.
- Hata kaydına eklenti ve CloudStream sürümünü, cihazı, kategoriyi, zamanı ve hata aşamasını yaz. Tam yayın URL’lerini, istek başlıklarını, anahtarları, ham parçaları ve kişisel dizinleri ekleme.
