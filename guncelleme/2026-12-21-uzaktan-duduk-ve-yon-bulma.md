# Güncelleme — 21 Aralık 2026: Uzaktan Düdük ve Yön Bulma

Bu güncelleme, enkaz altındaki kazazedenin yerinin **ses yoluyla** bulunmasını sağlar:

1. **Görevli**, radarda seçtiği kazazede cihazını Bluetooth üzerinden uzaktan **düdük çaldırabilir** ve bir **yön bulma paneli** ile cihaza yaklaşıp yaklaşmadığını görebilir.
2. **Kazazede**, SOS ekranındaki büyük **DÜDÜK** butonuyla telefonunu kendisi öttürebilir.

Düşük pil modunun ("Bencil Mod") davranışı **değiştirilmedi**. Ayrıntısı aşağıda.

---

## 1. Kullanıcı Açısından Ne Değişti?

### Görevli ekranı
- Radarda (klasik ya da topoloji) bir cihaza **dokunmak**, ya da triyaj listesindeki bir **karta dokunmak** o cihazı seçer. Karta dokunulunca ekran radara kayar.
- Seçilen cihaz için radarın altında **Yön Bulma paneli** açılır:
  - **Sinyal gücü çubuğu** (10 segment, kırmızıdan yeşile)
  - **Tahmini mesafe** ve dBm değeri
  - **YAKLAŞIYORSUNUZ / UZAKLAŞIYORSUNUZ / SABİT** göstergesi (son 8 sinyal ölçümüne göre)
  - Sinyal köprü telefonlar üzerinden geliyorsa, mesafenin köprüye ait olduğu uyarısı
  - Büyük **"HEDEFTE DÜDÜK ÇALDIR" / "DÜDÜĞÜ DURDUR"** butonu
- Triyaj kartlarının her birinde ayrıca küçük bir **Düdük / Durdur** butonu vardır.
- Düdük çalan cihazın etrafında radarda **turuncu ses dalgası halkaları** görünür. Seçili cihazın etrafında beyaz bir çerçeve olur.

### Kazazede ekranı
- SOS (enkaz altındayım) ekranındaki küçük düdük butonu, ekranın ortasında **büyük, yanıp sönen yuvarlak bir DÜDÜK butonuna** dönüştü.
- Görevli uzaktan düdük çaldırdığında her ekranın üstünde **"KURTARMA EKİBİ YAKINDA!"** şeridi çıkar. Uygulama arka plandaysa bildirim gelir.
- Kazazede şeritteki **"Sustur"** ile düdüğü kapatabilir. Bu durumda görevlinin istekleri **30 sn** boyunca yoksayılır.
- Düdük çalarken telefonun **alarm sesi en yükseğe** çekilir, düdük bitince eski seviyeye döner.
- Düdük sesi uluslararası düdük işaretine benzer bir ritimle çalar: **3 kısa ötüş + ara**, tekrar.

### Simülasyon (tek telefonla demo)
- Simülasyon → **Yerel Test** sekmesine **"Görevliden Uzaktan Düdük İsteği"** kartı eklendi. Görevliden istek gelmiş gibi davranır; kazazede tarafındaki ses ve şerit tek telefonda gösterilebilir.

---

## 2. Teknik Olarak Nasıl Çalışıyor?

### Yeni paket tipi: `BEEP_REQUEST (0x03)`
Paket yine **20 byte**'dır; bazı alanlar bu tipte farklı anlam taşır:

| Byte | Anlamı |
|---|---|
| `[0]` | `0x03` (BEEP_REQUEST) |
| `[1..4]` | İsteği gönderen görevlinin ID'si |
| `[5]` | Komut: `1 = başlat`, `0 = durdur` |
| `[9]` | Operasyon şehri (şehir izolasyonu aynen geçerli) |
| `[11..14]` | **Hedef cihazın ID'si** |
| `[16..19]` | Paketi en son aktaran köprü |

Bu paket köprülerden geçerken `[11..15]` alanları **ezilmez**, yalnızca sekme sayısı ve son köprü güncellenir. Böylece istek birkaç köprü üzerinden hedefe ulaşabilir. Mevcut `WAKE_UP` ve `VICTIM_DATA` paketlerinin yapısı değişmedi.

### Akış
1. Görevli butona basar. `AfetMeshViewModel.toggleRemoteBeep()` paketi oluşturur ve `MeshRouter.sendBeepRequest()` ile yayına koyar.
2. Aktif bir düdük isteği varken görevlinin yayın döngüsündeki **zaman dilimlerinin yarısı düdük paketine ayrılır**. Böylece çok sayıda kazazede sinyali aktarılırken bile istek hızla gider.
3. **Başlatma** isteği, görevli durdurana kadar (en fazla **2 dk**) tekrar yayınlanır. **Durdurma** isteği **10 sn** yayınlanır.
4. **Köprü** telefonlar isteği **15 sn** boyunca aktarır. Aynı isteği **4 sn** içinde tekrar aktarmazlar. Bencil moddaki köprüler aktarmaz.
5. **Hedef** telefon kendi ID'sini görünce komutu uygular ve **20 sn** öter. Görevli istemeye devam ettikçe süre uzar.
6. Düdük paketleri triyaj listesine ve topoloji haritasına **eklenmez**. Sadece komut taşırlar.

### Bencil Mod ile ilişkisi
- Bencil Mod **eskisi gibi** çalışıyor: pil %25'in altına inince Bluetooth taraması kapanıyor, telefon yalnızca kendi durumunu yayınlıyor.
- Bu yüzden **pili %25'in altındaki bir kazazede telefonu uzaktan düdük isteğini duyamaz.** Görevlinin Yön Bulma panelinde böyle cihazlar için turuncu bir uyarı gösterilir. Bu cihazlarda kazazedenin kendi DÜDÜK butonu kullanılmalıdır.
- Bencil moddaki köprü telefonlar düdük isteğini başkalarına aktarmaz.

---

## 3. Değişen Dosyalar

Tümü `app/src/main/java/com/afet/mesh/` altında:

| Dosya | Değişiklik |
|---|---|
| `model/MeshPacket.kt` | `BEEP_REQUEST` tipi, `beepRequest()` fabrika fonksiyonu, `targetDeviceId`, `isBeepStart`; aktarımda hedef alanını koruyan `nextHop()` |
| `router/MeshRouter.kt` | Düdük isteği yayını/aktarımı, `beepEvents`, `activeBeepTargets`, `sendBeepRequest()`, `simulateIncomingBeepRequest()`, yarı-yarıya zaman dilimi paylaşımı |
| `power/EmergencyAlarmController.kt` | `WhistleMode` (OFF / MANUAL / REMOTE), uzaktan düdük, 20 sn otomatik susma, 30 sn sustur, alarm sesini yükseltme |
| `AfetMeshContainer.kt` | Uzaktan düdük komutlarını uygulama genelinde dinleme (ekran kapalıyken de çalışır) |
| `AfetMeshViewModel.kt` | `toggleRemoteBeep()`, `sendRemoteBeep()`, `simulateIncomingBeepRequest()`; düdük durumu artık alarm denetleyicisinden geliyor |
| `service/MeshForegroundService.kt` | "Kurtarma ekibi yakınınızda" bildirimi |
| `MainActivity.kt` | Yeni durumların ve fonksiyonların ekranlara bağlanması |
| `ui/rescuer/RescuerDashboard.kt` | Yön Bulma paneli (pili <%25 olan cihazlar için uyarı dahil), seçim mantığı, kartlarda düdük butonu, radarda ses halkaları, klasik radarda dokunarak seçme |
| `ui/victim/VictimScreens.kt` | Büyük DÜDÜK butonu, "KURTARMA EKİBİ YAKINDA!" şeridi |
| `ui/components/SimulationSheet.kt` | Yerel Test'e uzaktan düdük kartı |

Yeni test dosyası: `app/src/test/java/com/afet/mesh/router/RemoteBeepTest.kt`
- Paketin kodlanıp çözülmesi ve köprülerden geçerken hedefin korunması
- Görevlinin isteği hemen yayınlaması ve durdurması
- Hedefin komutu alması, aktarmaması, haritaya eklememesi
- Farklı şehirdeki cihazın isteği yoksayması
- Köprünün aktarması; bencil moddaki cihazın aktarmaması

---

## 4. Nasıl Denenir?

- **Tek telefon / emülatör:** Simülasyon → Yerel Test → "Düdük İsteği Gönder". Görevli modunda simülasyon düğümlerini seçip paneli ve halkaları görebilirsin. Emülatörde Bluetooth olmadığından istek gerçek bir cihaza gitmez.
- **Gerçek test:** İki Android telefon gerekir. Biri görevli modunda (`afad` / `1122`), diğeri kazazede modunda olur. Görevli radarda kazazedeyi seçip **HEDEFTE DÜDÜK ÇALDIR**'a basar.

## 5. Bilinen Sınırlar ve Sonraki Adımlar
- Pili %25'in altındaki (Bencil Mod) telefonlar taramayı kapattığı için uzaktan düdük isteğini alamaz.
- Kazazede telefonu isteği aldığını görevliye **geri bildirmiyor**. Görevli sesi duyarak anlar. İleride bir "aldım" paketi eklenebilir.
- Mesafe Bluetooth sinyal gücünden tahmin edilir. Beton ve enkaz sinyali zayıflattığı için metre değeri kaba bir tahmindir. Asıl işe yarayan şey yaklaşma/uzaklaşma eğilimidir.
- "Yaklaşınca otomatik düdük çal" seçeneği henüz yok.
- Projenin yolu Türkçe karakter içermemeli (örn. `C:\mobilProje\AfetMesh-main`). Yoksa Gradle "non-ASCII characters" hatası verir.
