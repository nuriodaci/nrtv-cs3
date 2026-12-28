# NRTV rehberi

Bu depo yalnızca standart Android CloudStream için NRTV eklentisini içerir. APK derlemek veya sunucu çalıştırmak gerekmez.

## Kurulum ve güncelleme

**Depo ile (önerilen):** CloudStream → Ayarlar → Uzantılar → Depo ekle → `https://raw.githubusercontent.com/nuriodaci/nrtv-cs3/main/repo.json`. Depodan **NRTV**'yi indir. Yeni sürüm yayınlandığında CloudStream güncellemeyi kendisi gösterir (depo bilgisi 15 dakika önbellekte tutulur).

**Elle:**

1. [Son sürümden](https://github.com/nuriodaci/nrtv-cs3/releases/latest) `NRTV.cs3` dosyasını indir. Dosya adı `.zip` ile bitmemeli.
2. CloudStream’in dosyalara erişmesine izin ver. Dahili depolamada `Cloudstream3/plugins/` klasörünü oluştur.
3. Dosyayı bu klasöre kopyala. Güncellerken eskisinin üzerine yaz; ikinci bir NRTV kopyası bırakma.
4. CloudStream’i tamamen kapatıp aç. Kaynaklarda **NRTV**’yi seç. Gerekirse Türkçe dilini ve canlı TV türünü etkinleştir.

Bazı yayınlardaki özel biçimli video parçalarını yalnızca uygulamanın dahili oynatıcısı dönüştürür. Harici oynatıcı, indirme ve Chromecast bu sürümün hedefi değil. Paket imzasızdır; güvendiğin bir kopyayı kullan.

## Geliştirme

README dosyalarında ve commit mesajlarında yayın kaynağı adlarını kullanma. Yeni bir klonda otomatik denetimi etkinleştirmek için `git config --local core.hooksPath .githooks` çalıştır.

Komutları bu deponun kökünde çalıştır. JDK 17+ (JDK 21 ile denendi), Python 3.10+ ve ilk derlemede internet gerekir. Android SDK gerekmez.

```sh
python build.py --test
python tools/check_package.py
```

`build.py` derleyici ve kütüphaneleri `build/deps/` altına indirir, SHA-256 değerlerini `deps.sha256.json` ile karşılaştırır. Kotlin kaynakları JVM sınıflarına, ardından D8 ile Android DEX’e çevrilir. Çıktı `dist/NRTV.cs3` dosyasıdır. Android API hedefinin alt sınırı 23’tür; gerçek uyumluluk CloudStream sürümüne de bağlıdır.

- `python build.py`: sadece derle.
- `python build.py --test`: derle, yapay HTTP yanıtları ile kategori, önbellek, sunucu yedeği ve parça yönlendirme testlerini çalıştır. Canlı kaynaklara istek göndermez.
- `python build.py --test --live`: gerçek ağda tüm kategorileri, ilk kanalların HLS listelerini ve seçili dört kanaldan birer video parçasını dener. **Çıktıda FAILED ara**; canlı hatalar yakalandığı için sıfır çıkış kodu tek başına başarı sayılmaz.
- `python build.py --test --fixtures fixtures`: yerel referans kaydıyla test eder. Kayıtlar repoda yoktur. [Beklenen dosyalar](WPNG.md).
- `python tools/check_package.py`: arşiv, manifest, DEX ve giriş sınıfını çevrimdışı kontrol eder. Telefonda çalıştığını kanıtlamaz.

Derleme testlerden önce paketi yeniler. Hatalı bir testten sonra üretilen paketi yayımlama.

## Kod haritası

| Yol | Sorumluluk |
|---|---|
| [NrtvPlugin.kt](../src/NrtvPlugin.kt) | Eklenti kaydı, ana sayfa, arama, kanal ayrıntıları ve oynatıcı bağlantısı |
| [Catalog.kt](../src/Catalog.kt) | Kaynak keşfi, kanal kimliği, önbellek, HLS kontrolü |
| [SplitTls.kt](../src/SplitTls.kt) | Bağlantı seviyesinde başarısız olan sayfa isteğini, ilk TLS kaydını iki TCP parçasına bölerek bir kez yeniden dener (ISS engeli). SSLEngine kullanır; Android'de socket sarmalayıcı çalışmaz çünkü Conscrypt doğrudan dosya tanımlayıcısına yazar |
| [Wpng.kt](../src/Wpng.kt) | Cihazdaki Kotlin WPNG v5 çözücüsü |
| [Test.kt](../test/Test.kt) | JVM testleri |
| [wpng.mjs](../reference/wpng.mjs) | Bağımsız karşılaştırma aracı; eklentinin içine girmez |

## Sürüm hazırlama

CloudStream depo adresi `repo.json` → `plugins.json` → GitHub release dosyası zinciriyle çalışır. `plugins.json` içindeki `fileHash`, release'e yüklenen `NRTV.cs3` ile **birebir** aynı olmalıdır; aksi halde CloudStream kurulumu reddeder.

1. [Bakım rehberini](BAKIM.md) kullanarak değişikliği ve varsa yeni testi ekle.
2. [manifest.json](../manifest.json) içindeki sayısal `version` değerini artır (ör. 1 → 2). Giriş sınıfı Kotlin paket ve sınıf adıyla aynı kalmalı.
3. Son derlemeyi yap ve testleri çalıştır: `python build.py --test`, `python tools/check_package.py`. Gerçek Android cihazda tüm kategorileri, aramayı ve kanal değiştirmeyi dene.
4. `python tools/make_repo.py` çalıştır. GitHub etiketi sayısal eklenti sürümünden farklıysa `--tag v8.1` gibi açıkça belirt. `plugins.json` etiketi ve dosya özetini alır. **Bundan sonra yeniden derleme yapma**; her derleme farklı bir dosya üretir.
5. `dist/NRTV.cs3`, `manifest.json`, `plugins.json` dosyalarını birlikte commit et. `plugins.json` adresindeki etiketi bu commit için oluştur ve gönder.
6. GitHub'da aynı etiketle bir release oluştur ve **aynı** `dist/NRTV.cs3` dosyasını `NRTV.cs3` adıyla ekle. Dosya yayımlandıktan sonra `main` dalını gönder.
7. Kontrol: `plugins.json` içindeki adresten indirilen dosyanın SHA-256 değeri `fileHash` ile aynı olmalı.

Test verilerini ve ağ kayıtlarını yayımlama.
