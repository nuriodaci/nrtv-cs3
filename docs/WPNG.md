# WPNG v5 — karşılaştırma notları

[Üretim kodu](../src/Wpng.kt) Kotlin’dir. [JavaScript referansı](../reference/wpng.mjs) yalnızca yerel karşılaştırma içindir. Cihazda Node.js, WebView veya WebAssembly gerektirmez.

## Hangi yanıt işleniyor?

Selçuk için oynatıcı yanıtının PNG imzası kontrol edilir. Düz TS parçaları ve HLS listeleri değiştirilmez. Bir PNG dosyası olması, içeriğin desteklenen WPNG sürümü olduğunu tek başına kanıtlamaz.

- Desteklenen taşıyıcı: 8 bit RGB, interlace olmayan PNG. Kotlin tarafı 4 milyon pikseli ve interceptor 8 MiB üzerindeki PNG girişlerini reddeder.
- Başlık ve blok alanı doğrulanır; bloklar mantıksal sıraya alınır. Dolgu baytları da bütünlük kontrolünün bir parçası olabilir; kesilmemelidir.
- Kimlik doğrulaması başarısız olursa çıktı kullanılmaz. Sonuçta her 188 baytlık MPEG-TS paketinin başlangıcı kontrol edilir. Bu kontrol görüntü ve ses kalitesini ölçmez.

## Kayıtlı örnekle regresyon testi

Orijinal test kaydı mevcutsa aşağıdaki dosyaları yerel `fixtures/` klasöründe tut. Bu dizin Git tarafından yok sayılır.

| Dosya | İçerik |
|---|---|
| `selcuk.html` | Giriş sayfası |
| `selmain.html` | Kanal listesi sayfası |
| `cfg.bin` | Oynatıcı yapılandırma yanıtı |
| `pl.m3u8` | Örnek HLS listesi |
| `seg.bin` | Kayıtlı PNG taşıyıcısı |

```sh
python build.py --test --fixtures fixtures
node reference/wpng.mjs fixtures/seg.bin
```

İkinci komut yalnızca `seg.bin` ve güncel Node.js gerektirir. Eski örneğin beklenen sonucu: **1.969.300 bayt**, 10.475 TS paketi, SHA-256 `1dece7274d9c02bd1ae8f16ed5f185397ff109ce10191cf0a5cf0addc3f43477`.

## Yeni örneği değerlendirirken

1. Eski örneği değiştirme. Yeni bir örneğe eski videonun özetini uygulama; içerik farklıysa özet de farklıdır.
2. Aynı girdiyi iki uygulamada karşılaştır. Eski örnek bozulduysa son kod değişikliğini, yalnızca yeni örnek bozulduysa yanıt türünü, indirmenin tamamlandığını ve biçim sürümünü kontrol et.
3. Kotlin ve referans sonuçları ayrışıyorsa önce RGB boyutları, başlık ve sınır kontrollerini karşılaştır. İki uygulama aynı hatayı veriyorsa desteklenmeyen sürüm veya bozuk girdi olasılığını değerlendir.
4. Etiket veya TS kontrolünü devre dışı bırakma. Yeni sürüm desteğini ayrı bir testle doğrula. Bağımsız doğrulama yapılmadan yalnızca test geçsin diye beklenen özeti değiştirme.
